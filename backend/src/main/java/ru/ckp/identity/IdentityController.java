package ru.ckp.identity;

import jakarta.validation.Valid;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;
import static ru.ckp.identity.IdentityDtos.*;

@RestController
@RequestMapping("/api/v1")
public class IdentityController {
    private final IdentityService identity;
    public IdentityController(IdentityService identity) { this.identity = identity; }

    @GetMapping("/users")
    @Operation(summary="Список пользователей организации", description="ADMIN. Пагинация с нуля; size 1–100. Сортировка username, displayName, role, enabled или createdAt, направление asc/desc.")
    public UserPage users(@AuthenticationPrincipal TenantPrincipal actor,
                          @RequestParam(defaultValue="0") int page, @RequestParam(defaultValue="20") int size,
                          @RequestParam(defaultValue="username") String sort, @RequestParam(defaultValue="asc") String direction) {
        return identity.list(actor,page,size,sort,direction);
    }

    @GetMapping("/users/{id}")
    @Operation(summary="Получить пользователя", description="ADMIN. Пользователь другой организации недоступен (404).")
    public UserView user(@AuthenticationPrincipal TenantPrincipal actor, @PathVariable UUID id) {
        return identity.get(actor,id);
    }

    @PostMapping("/users")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary="Создать пользователя", description="ADMIN. Возвращает одноразовый setupToken на 30 минут. До установки пароля вход недоступен. Ответ не кэшируется.")
    public ResponseEntity<SetupResult> create(@AuthenticationPrincipal TenantPrincipal actor, @Valid @RequestBody CreateUser input) {
        return ResponseEntity.status(HttpStatus.CREATED).header(HttpHeaders.CACHE_CONTROL,"no-store").body(identity.create(actor,input));
    }

    @PatchMapping("/users/{id}")
    @Operation(summary="Изменить отображаемое имя пользователя", description="ADMIN. Изменение применяется только в текущей организации.")
    public UserView update(@AuthenticationPrincipal TenantPrincipal actor, @PathVariable UUID id, @Valid @RequestBody UpdateUser input) {
        return identity.update(actor,id,input);
    }

    @PatchMapping("/users/{id}/role")
    @Operation(summary="Изменить роль пользователя", description="ADMIN. Роли ADMIN, OPERATOR, VIEWER. Понижение последнего действующего администратора запрещено: 409 LAST_ADMIN.")
    public UserView role(@AuthenticationPrincipal TenantPrincipal actor, @PathVariable UUID id, @Valid @RequestBody ChangeRole input) {
        return identity.changeRole(actor,id,input);
    }

    @PostMapping("/users/{id}/disable")
    @Operation(summary="Отключить пользователя", description="ADMIN. Отзывает доступ и ссылку установки пароля. Последний действующий администратор защищён: 409 LAST_ADMIN.")
    public UserView disable(@AuthenticationPrincipal TenantPrincipal actor, @PathVariable UUID id) {
        return identity.setEnabled(actor,id,false);
    }

    @PostMapping("/users/{id}/enable")
    @Operation(summary="Включить пользователя", description="ADMIN. При отсутствии пароля требуется отдельный сброс и установка пароля.")
    public UserView enable(@AuthenticationPrincipal TenantPrincipal actor, @PathVariable UUID id) {
        return identity.setEnabled(actor,id,true);
    }

    @PostMapping("/users/{id}/reset-password")
    @Operation(summary="Запросить сброс пароля", description="ADMIN. Немедленно отзывает прежний пароль и выдаёт единственный setupToken на 30 минут. Последний действующий администратор защищён: 409 LAST_ADMIN.")
    public ResponseEntity<SetupResult> reset(@AuthenticationPrincipal TenantPrincipal actor, @PathVariable UUID id) {
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL,"no-store").body(identity.resetPassword(actor,id));
    }

    @GetMapping("/me")
    @Operation(summary="Текущий пользователь", description="Любой аутентифицированный пользователь; включает организацию и дату изменения пароля.")
    public MeView me(@AuthenticationPrincipal TenantPrincipal actor) { return identity.me(actor); }

    @PostMapping("/me/change-password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary="Изменить собственный пароль", description="Требуется текущий пароль. Новый пароль: минимум 12 символов Unicode, максимум 72 байта UTF-8; должен отличаться от прежнего. После 204 используйте новые Basic credentials.")
    public ResponseEntity<Void> changePassword(@AuthenticationPrincipal TenantPrincipal actor, @Valid @RequestBody ChangePassword input) {
        identity.changePassword(actor,input);
        return ResponseEntity.noContent().header(HttpHeaders.CACHE_CONTROL,"no-store").build();
    }

    @PostMapping("/auth/password-setup")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary="Установить пароль по одноразовому токену", description="Анонимный POST с X-CKP-Request: true. Токен действует 30 минут и используется один раз. Пароль: минимум 12 символов Unicode и максимум 72 байта UTF-8.")
    public ResponseEntity<Void> setup(@Valid @RequestBody PasswordSetup input) {
        identity.setupPassword(input);
        return ResponseEntity.noContent().header(HttpHeaders.CACHE_CONTROL,"no-store").build();
    }
}
