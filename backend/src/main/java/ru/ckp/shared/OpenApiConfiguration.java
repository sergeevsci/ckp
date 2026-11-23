package ru.ckp.shared;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;
import java.util.Set;

@Configuration
public class OpenApiConfiguration {
    @Bean OpenAPI applicationApi() {
        return new OpenAPI()
                .info(new Info().title("Цифровой Контроль Партии").version("0.4.0")
                        .description("Локальный MVP. HTTP Basic, глобально уникальные логины, организация из principal. "
                                + "ADMIN управляет сотрудниками и каталогом; OPERATOR выполняет операции с поставками; "
                                + "VIEWER читает данные и экспортирует отчёты. Все роли меняют собственный пароль."))
                .components(new Components().addSecuritySchemes("basicAuth",
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("basic")))
                .addSecurityItem(new SecurityRequirement().addList("basicAuth"));
    }

    @Bean OpenApiCustomizer requestSecurityDocumentation() {
        return api -> api.getPaths().forEach((path, item) -> item.readOperationsMap().forEach((method, operation) -> {
            boolean write = !Set.of(PathItem.HttpMethod.GET, PathItem.HttpMethod.HEAD, PathItem.HttpMethod.OPTIONS).contains(method);
            boolean setup = path.equals("/api/v1/auth/password-setup") && method == PathItem.HttpMethod.POST;
            if (setup || path.equals("/api/health")) operation.setSecurity(List.of());
            else operation.getResponses().addApiResponse("401", new ApiResponse()
                    .description("Отсутствуют действующие credentials; учётная запись заблокирована или пароль отозван."));
            if (write) {
                operation.addParametersItem(new Parameter().in("header").name("X-CKP-Request").required(true)
                        .description("Обязательное значение true. Если передан Origin, он должен входить в разрешённый список.")
                        .schema(new StringSchema()._enum(List.of("true"))));
                operation.getResponses().addApiResponse("400", new ApiResponse()
                        .description("Некорректный ввод, неизвестные JSON-поля или недействительный одноразовый токен."));
                operation.getResponses().addApiResponse("403", new ApiResponse()
                         .description("Недостаточно прав либо не пройдена проверка Origin/X-CKP-Request."));
                operation.getResponses().addApiResponse("409", new ApiResponse()
                        .description("Конкурентное изменение версии, архивная поставка или повтор Idempotency-Key с другим содержимым."));
                if (operation.getParameters()!=null) operation.getParameters().stream()
                        .filter(p -> "Idempotency-Key".equals(p.getName())).forEach(p -> p
                                .description("Ключ технического запроса: 1–128 видимых ASCII-символов. Область: организация, пользователь, операция и объект. "
                                        + "В течение 24 часов тот же ключ и запрос возвращают исходный результат; другое содержимое — 409. "
                                        + "Настоящий повторный скан использует новый ключ.")
                                .schema(new StringSchema().minLength(1).maxLength(128)));
            }
            if (path.startsWith("/api/v1/users")) {
                operation.getResponses().addApiResponse("403", new ApiResponse().description("Требуется роль ADMIN."));
                if (path.contains("{id}")) operation.getResponses().addApiResponse("404",
                        new ApiResponse().description("Объект не найден, включая UUID другой организации."));
                if (write) operation.getResponses().addApiResponse("409", new ApiResponse()
                        .description("Логин недоступен или операция лишает организацию последнего активного ADMIN с установленным паролем."));
            }
        }));
    }
}
