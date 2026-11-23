package ru.ckp.shared;

import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import java.util.Map;
import java.util.UUID;

@RestControllerAdvice
public class ApiErrors {
    @ExceptionHandler(ApiException.class)
    ResponseEntity<?> api(ApiException ex) { return ResponseEntity.status(ex.status).body(Map.of("code", ex.code, "message", ex.getMessage())); }
    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class,
            org.springframework.web.bind.ServletRequestBindingException.class,
            org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class})
    ResponseEntity<?> invalid(Exception ex) { return ResponseEntity.badRequest().body(Map.of("code", "INVALID_INPUT", "message", "Некорректный формат или обязательные поля запроса")); }
    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<?> conflict(Exception ex) { return ResponseEntity.status(409).body(Map.of("code", "CONFLICT", "message", "Запись уже существует или нарушена связь данных")); }
    @ExceptionHandler(org.springframework.dao.ConcurrencyFailureException.class)
    ResponseEntity<?> concurrent(Exception ex) { return ResponseEntity.status(409).body(Map.of("code","CONCURRENT_CHANGE",
            "message","Данные изменяются другим пользователем. Обновите данные и повторите действие")); }
    @ExceptionHandler(Exception.class)
    ResponseEntity<?> unexpected(Exception ex) {
        String trace = UUID.randomUUID().toString();
        // Exception messages may contain imported codes, credentials or database values.
        LoggerFactory.getLogger(getClass()).error("Request failed trace={} type={}", trace, ex.getClass().getSimpleName());
        return ResponseEntity.internalServerError().body(Map.of("code", "INTERNAL_ERROR", "message", "Ошибка обработки. Идентификатор: " + trace));
    }
}
