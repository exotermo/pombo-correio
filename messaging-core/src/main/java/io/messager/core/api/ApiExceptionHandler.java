package io.messager.core.api;

import io.messager.core.application.ChannelAdapterRegistry;
import io.messager.core.application.ChannelCredentialRepository;
import io.messager.core.application.OutboundMessageRepository;
import io.messager.core.application.SendMessageUseCase;
import io.messager.core.domain.InvalidChannelTransitionException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.web.server.ResponseStatusException;
import java.util.NoSuchElementException;
import io.messager.core.infrastructure.telegram.TelegramAdapter;
import io.messager.core.infrastructure.security.DashboardAuthService;
import io.messager.core.infrastructure.discord.DiscordAdapter;
import io.messager.core.infrastructure.email.EmailAdapter;
import io.messager.core.infrastructure.sms.TwilioSmsAdapter;
import io.messager.core.infrastructure.printing.IppPrinterClient;

// Maps domain/persistence failures to stable, non-leaking HTTP error codes — same shape as
// ApiExceptionHandler.java in the Hermes repo's hermes-app.
@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler(ChannelCredentialRepository.UnavailableException.class)
    public ResponseEntity<ErrorResponse> channelCredentialUnavailable(ChannelCredentialRepository.UnavailableException exception) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
            .body(new ErrorResponse("channel_credentials_unavailable", "channel credential encryption is not configured"));
    }

    @ExceptionHandler({DiscordAdapter.DiscordUnavailableException.class,EmailAdapter.EmailUnavailableException.class,
                       TwilioSmsAdapter.SmsUnavailableException.class,IppPrinterClient.PrinterUnavailableException.class})
    public ResponseEntity<ErrorResponse> externalServiceUnavailable(RuntimeException exception) {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(new ErrorResponse("channel_external_unavailable", "external channel or printer did not complete the request"));
    }

    @ExceptionHandler(TwilioSmsAdapter.SenderNotOwnedException.class)
    public ResponseEntity<ErrorResponse> smsSenderNotOwned(TwilioSmsAdapter.SenderNotOwnedException exception) {
        return ResponseEntity.badRequest().body(new ErrorResponse("sms_sender_not_owned", exception.getMessage()));
    }

    @ExceptionHandler(DashboardAuthService.AuthException.class)
    public ResponseEntity<ErrorResponse> dashboardLoginFailed(DashboardAuthService.AuthException exception) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(new ErrorResponse("invalid_login", "credentials or verification code are invalid"));
    }

    @ExceptionHandler(DashboardAuthService.InvalidTokenException.class)
    public ResponseEntity<ErrorResponse> dashboardTokenFailed(DashboardAuthService.InvalidTokenException exception) {
        return ResponseEntity.badRequest().body(new ErrorResponse("invalid_token", "token is invalid, expired, or already used"));
    }

    @ExceptionHandler(DashboardAuthService.RateLimitedException.class)
    public ResponseEntity<ErrorResponse> dashboardRateLimit(DashboardAuthService.RateLimitedException exception) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).header("Retry-After", "30").body(new ErrorResponse("rate_limited", "too many requests"));
    }

    @ExceptionHandler(DashboardAuthService.UnavailableException.class)
    public ResponseEntity<ErrorResponse> dashboardUnavailable(DashboardAuthService.UnavailableException exception) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(new ErrorResponse("dashboard_auth_unavailable", "dashboard authentication is not configured"));
    }

    @ExceptionHandler(DashboardAuthService.UserAlreadyExistsException.class)
    public ResponseEntity<ErrorResponse> dashboardUserExists(DashboardAuthService.UserAlreadyExistsException exception) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorResponse("dashboard_user_exists", "user already exists"));
    }

    @ExceptionHandler(TelegramAdapter.InvalidBotTokenException.class)
    public ResponseEntity<ErrorResponse> invalidTelegramToken(TelegramAdapter.InvalidBotTokenException exception) {
        return ResponseEntity.badRequest().body(new ErrorResponse("invalid_bot_token", "Telegram bot token is invalid or unauthorized"));
    }

    @ExceptionHandler(TelegramAdapter.TelegramUnavailableException.class)
    public ResponseEntity<ErrorResponse> telegramUnavailable(TelegramAdapter.TelegramUnavailableException exception) {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(new ErrorResponse("telegram_unavailable", "Telegram API did not complete the request"));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponse> invalidRequest(MethodArgumentNotValidException exception) {
        return ResponseEntity.badRequest().body(new ErrorResponse("validation_error", "request validation failed"));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, IllegalArgumentException.class})
    public ResponseEntity<ErrorResponse> malformedRequest(Exception exception) {
        return ResponseEntity.badRequest().body(new ErrorResponse("validation_error", "request body is invalid"));
    }

    @ExceptionHandler(DuplicateKeyException.class)
    public ResponseEntity<ErrorResponse> duplicate(DuplicateKeyException exception) {
        String detail = String.valueOf(exception.getMessage());
        if (detail.contains("groups")) return error(HttpStatus.CONFLICT, "group_name_conflict", "group name already exists");
        return error(HttpStatus.CONFLICT, "conflict", "resource already exists");
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ErrorResponse> status(ResponseStatusException exception) {
        return byStatus(HttpStatus.valueOf(exception.getStatusCode().value()));
    }

    @ExceptionHandler(org.springframework.security.access.AccessDeniedException.class)
    public ResponseEntity<ErrorResponse> accessDenied(org.springframework.security.access.AccessDeniedException exception) {
        return byStatus(HttpStatus.FORBIDDEN);
    }

    @ExceptionHandler(org.springframework.security.core.AuthenticationException.class)
    public ResponseEntity<ErrorResponse> unauthenticated(org.springframework.security.core.AuthenticationException exception) {
        return byStatus(HttpStatus.UNAUTHORIZED);
    }

    @ExceptionHandler(org.springframework.web.servlet.resource.NoResourceFoundException.class)
    public ResponseEntity<ErrorResponse> noRoute(org.springframework.web.servlet.resource.NoResourceFoundException exception) {
        return byStatus(HttpStatus.NOT_FOUND);
    }

    @ExceptionHandler(org.springframework.web.HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ErrorResponse> methodNotAllowed(org.springframework.web.HttpRequestMethodNotSupportedException exception) {
        return error(HttpStatus.METHOD_NOT_ALLOWED, "method_not_allowed", "method is not allowed for this resource");
    }

    @ExceptionHandler(org.springframework.web.HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ErrorResponse> mediaType(org.springframework.web.HttpMediaTypeNotSupportedException exception) {
        return error(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "unsupported_media_type", "content type is not supported");
    }

    @ExceptionHandler({org.springframework.web.bind.ServletRequestBindingException.class,
                       org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class,
                       org.springframework.web.bind.MissingRequestHeaderException.class})
    public ResponseEntity<ErrorResponse> badParameter(Exception exception) {
        return error(HttpStatus.BAD_REQUEST, "validation_error", "request parameters are invalid");
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<ErrorResponse> illegalState(IllegalStateException exception) {
        return error(HttpStatus.CONFLICT, "conflict", "the resource is not in a state that allows this operation");
    }

    @ExceptionHandler(io.messager.core.application.ApiProblem.class)
    public ResponseEntity<ErrorResponse> problem(io.messager.core.application.ApiProblem problem) {
        return error(problem.status(), problem.code(), problem.getMessage());
    }

    @ExceptionHandler(NoSuchElementException.class)
    public ResponseEntity<ErrorResponse> missingResource(NoSuchElementException exception) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ErrorResponse("not_found", "resource not found"));
    }

    @ExceptionHandler(InvalidChannelTransitionException.class)
    public ResponseEntity<ErrorResponse> invalidTransition(InvalidChannelTransitionException exception) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
            .body(new ErrorResponse("invalid_channel_transition", "the channel is not in a state that allows this operation"));
    }

    @ExceptionHandler(ObjectOptimisticLockingFailureException.class)
    public ResponseEntity<ErrorResponse> concurrentModification(ObjectOptimisticLockingFailureException exception) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
            .body(new ErrorResponse("concurrent_modification", "the resource was modified concurrently; retry with fresh data"));
    }

    @ExceptionHandler(ChannelAdapterRegistry.UnsupportedChannelTypeException.class)
    public ResponseEntity<ErrorResponse> unsupportedChannelType(ChannelAdapterRegistry.UnsupportedChannelTypeException exception) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
            .body(new ErrorResponse("channel_adapter_unavailable", "this channel type has no adapter configured on this deployment"));
    }

    @ExceptionHandler(SendMessageUseCase.ChannelNotFoundException.class)
    public ResponseEntity<ErrorResponse> sendChannelNotFound(SendMessageUseCase.ChannelNotFoundException exception) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
            .body(new ErrorResponse("channel_not_found", "channel not found"));
    }

    @ExceptionHandler(SendMessageUseCase.ChannelNotConnectedException.class)
    public ResponseEntity<ErrorResponse> sendChannelNotConnected(SendMessageUseCase.ChannelNotConnectedException exception) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
            .body(new ErrorResponse("channel_not_connected", "channel is not connected"));
    }

    @ExceptionHandler(SendMessageUseCase.RateLimitExceededException.class)
    public ResponseEntity<ErrorResponse> rateLimitExceeded(SendMessageUseCase.RateLimitExceededException exception) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).header("Retry-After", "30")
            .body(new ErrorResponse("rate_limit_exceeded", "too many outbound messages for this conversation; try again shortly"));
    }

    @ExceptionHandler(OutboundMessageRepository.OptimisticLockException.class)
    public ResponseEntity<ErrorResponse> outboundOptimisticLock(OutboundMessageRepository.OptimisticLockException exception) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
            .body(new ErrorResponse("concurrent_modification", "the resource was modified concurrently; retry with fresh data"));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> unexpected(Exception exception) {
        // Body never echoes exception text; the request id in X-Request-Id correlates with this log line.
        org.slf4j.LoggerFactory.getLogger(ApiExceptionHandler.class).error("unhandled exception", exception);
        return error(HttpStatus.INTERNAL_SERVER_ERROR, "internal_error", "an unexpected error occurred");
    }

    static ResponseEntity<ErrorResponse> byStatus(HttpStatus status) {
        return switch (status) {
            case BAD_REQUEST -> error(status, "validation_error", "request is invalid");
            case UNAUTHORIZED -> error(status, "unauthorized", "authentication is required");
            case FORBIDDEN -> error(status, "forbidden", "operation is not allowed");
            case NOT_FOUND -> error(status, "not_found", "resource not found");
            case CONFLICT -> error(status, "conflict", "the resource is not in a state that allows this operation");
            case UNPROCESSABLE_ENTITY -> error(status, "unprocessable", "request could not be processed");
            case TOO_MANY_REQUESTS -> ResponseEntity.status(status).header("Retry-After", "30").body(new ErrorResponse("rate_limited", "too many requests"));
            default -> error(status, status.is5xxServerError() ? "server_error" : "request_error", "request could not be completed");
        };
    }

    static ResponseEntity<ErrorResponse> error(HttpStatus status, String code, String message) {
        org.slf4j.MDC.put("error_code", code);
        return ResponseEntity.status(status).body(new ErrorResponse(code, message));
    }

    public record ErrorResponse(String code, String message) { }
}
