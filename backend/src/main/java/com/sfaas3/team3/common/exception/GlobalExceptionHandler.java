package com.sfaas3.team3.common.exception;

import com.sfaas3.team3.common.exception.ErrorResponse.Detail;
import com.sfaas3.team3.common.exception.ErrorResponse.ErrorDetail;
import com.sfaas3.team3.masterdata.repository.MasterDataVersionConflictException;
import com.sfaas3.team3.masterdata.service.MasterDataImportInvalidException;
import com.sfaas3.team3.masterdata.service.MasterDataWorkbookUnreadableException;
import com.sfaas3.team3.plan.service.PlanAlreadyReleasedException;
import com.sfaas3.team3.plan.service.PlanConflictException;
import com.sfaas3.team3.plan.service.PlanInvalidException;
import com.sfaas3.team3.plan.service.PlanPublishFailedException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSourceResolvable;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

/**
 * Controller·Service 예외를 하나의 ErrorResponse 형식으로 바꾼다 (interface.md §6, AGENTS.md §5).
 * 응답에는 입력값(rejected value), SQL, 스택 트레이스를 넣지 않는다.
 * Security 필터의 401·403은 SecurityConfig가 같은 형식(ErrorResponse.of)으로 쓴다.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ErrorResponse> handleBusiness(BusinessException e) {
        return respond(e.errorCode(), e.getMessage(), List.of());
    }

    @ExceptionHandler(RequestValidationException.class)
    public ResponseEntity<ErrorResponse> handleRequestValidation(RequestValidationException e) {
        return respond(ErrorCode.VALIDATION_ERROR, null, List.of(e.detail()));
    }

    @ExceptionHandler(PlanInvalidException.class)
    public ResponseEntity<ErrorResponse> handleInvalidPlan(PlanInvalidException e) {
        return respond(ErrorCode.PLAN_INVALID, e.getMessage(), e.errors());
    }

    @ExceptionHandler({PlanAlreadyReleasedException.class, PlanConflictException.class})
    public ResponseEntity<ErrorResponse> handlePlanConflict(RuntimeException e) {
        return respond(ErrorCode.CONFLICT, e.getMessage(), List.of());
    }

    @ExceptionHandler(PlanPublishFailedException.class)
    public ResponseEntity<ErrorResponse> handlePlanPublishFailure(PlanPublishFailedException e) {
        return respond(ErrorCode.MQTT_UNAVAILABLE, e.getMessage(), List.of());
    }

    /** 기준정보 Excel 반영의 검증 실패 (docs/api/master-data-admin.md 3.4·3.5). errors[{sheet,row,field,reason}] */
    @ExceptionHandler(MasterDataImportInvalidException.class)
    public ResponseEntity<ErrorResponse> handleMasterDataImportInvalid(MasterDataImportInvalidException e) {
        return respond(ErrorCode.VALIDATION_ERROR, "기준정보 검증에 실패했습니다.", e.errors());
    }

    /** Excel 통합 문서로 읽을 수 없는 업로드(빈 파일, xlsx 아님, 손상). 검증·반영 모두 공통 400 */
    @ExceptionHandler(MasterDataWorkbookUnreadableException.class)
    public ResponseEntity<ErrorResponse> handleUnreadableWorkbook(MasterDataWorkbookUnreadableException e) {
        return respond(ErrorCode.VALIDATION_ERROR, null, List.of(new ErrorDetail("file", e.getMessage())));
    }

    /** If-Match 버전이 지금 기준정보 버전과 다르다 */
    @ExceptionHandler(MasterDataVersionConflictException.class)
    public ResponseEntity<ErrorResponse> handleMasterDataVersionConflict(MasterDataVersionConflictException e) {
        return respond(ErrorCode.CONFLICT, e.getMessage(), List.of());
    }

    /** multipart 크기 제한(spring.servlet.multipart.max-file-size·max-request-size) 초과. 모든 업로드 API 공통 */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ErrorResponse> handleTooLarge(MaxUploadSizeExceededException e) {
        return respond(ErrorCode.PAYLOAD_TOO_LARGE, null, List.of());
    }

    /** 요청 본문(@Valid) 검증 실패. 필드마다 첫 번째 이유 하나, 필드 이름은 요청 JSON 이름(snake_case). */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponse> handleBodyValidation(MethodArgumentNotValidException e) {
        List<ErrorDetail> errors = new ArrayList<>();
        e.getBindingResult().getFieldErrors().stream()
                .map(FieldError::getField)
                .distinct()
                .sorted()
                .forEach(field -> errors.add(new ErrorDetail(snakeCase(field),
                        e.getBindingResult().getFieldErrors(field).getFirst().getDefaultMessage())));
        return respond(ErrorCode.VALIDATION_ERROR, null, errors);
    }

    /** 경로 변수·쿼리 파라미터(@Pattern, @Min 등) 검증 실패. */
    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<ErrorResponse> handleParameterValidation(HandlerMethodValidationException e) {
        List<ErrorDetail> errors = new ArrayList<>();
        e.getParameterValidationResults().stream()
                .sorted(Comparator.comparing(r -> String.valueOf(r.getMethodParameter().getParameterName())))
                .forEach(result -> result.getResolvableErrors().stream()
                        .map(MessageSourceResolvable::getDefaultMessage)
                        .findFirst()
                        .ifPresent(reason -> errors.add(new ErrorDetail(
                                snakeCase(String.valueOf(result.getMethodParameter().getParameterName())), reason))));
        return respond(ErrorCode.VALIDATION_ERROR, null, errors);
    }

    /** 쿼리 파라미터 타입 오류(예: page=abc, int 범위를 넘는 값). 입력값은 응답에 넣지 않는다. */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ErrorResponse> handleTypeMismatch(MethodArgumentTypeMismatchException e) {
        return respond(ErrorCode.VALIDATION_ERROR, null,
                List.of(new ErrorDetail(snakeCase(e.getName()), "형식이 올바르지 않습니다.")));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorResponse> handleUnreadable(HttpMessageNotReadableException e) {
        return respond(ErrorCode.VALIDATION_ERROR, "요청 본문(JSON)을 읽을 수 없습니다.", List.of());
    }

    /**
     * 클라이언트가 이미 끊긴 비동기 응답(SSE 탭 닫기, 네트워크 끊김). 받을 사람이 없으므로 아무것도 쓰지 않는다.
     * 정상적인 상황이라 오류 로그도 남기지 않는다.
     */
    @ExceptionHandler(AsyncRequestNotUsableException.class)
    public void handleClientGone(AsyncRequestNotUsableException e) {
        // 응답을 쓸 수 없다
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleOther(Exception e) {
        // 404(없는 주소), 405(메서드) 같은 Spring MVC 표준 예외는 상태 코드를 그대로 쓴다.
        if (e instanceof org.springframework.web.ErrorResponse standard) {
            HttpStatusCode status = standard.getStatusCode();
            ErrorCode code = switch (status.value()) {
                case 404 -> ErrorCode.NOT_FOUND;
                case 405 -> ErrorCode.METHOD_NOT_ALLOWED;
                default -> status.is4xxClientError() ? ErrorCode.VALIDATION_ERROR : ErrorCode.INTERNAL_ERROR;
            };
            return ResponseEntity.status(status).body(ErrorResponse.of(status.value(), code));
        }
        // 예상하지 못한 오류: 서버 로그에만 남기고 응답은 일반 문구.
        log.error("처리하지 못한 오류", e);
        return respond(ErrorCode.INTERNAL_ERROR, null, List.of());
    }

    static HttpStatus statusOf(ErrorCode code) {
        return switch (code) {
            case VALIDATION_ERROR, PLAN_INVALID -> HttpStatus.BAD_REQUEST;
            case INVALID_CREDENTIALS, ACCOUNT_DEACTIVATED, UNAUTHENTICATED -> HttpStatus.UNAUTHORIZED;
            case FORBIDDEN, ADMIN_OPERATION_NOT_ALLOWED -> HttpStatus.FORBIDDEN;
            case USER_ALREADY_EXISTS, ADMIN_ALREADY_LOGGED_IN, CONFLICT -> HttpStatus.CONFLICT;
            case USER_NOT_FOUND, NOT_FOUND -> HttpStatus.NOT_FOUND;
            case METHOD_NOT_ALLOWED -> HttpStatus.METHOD_NOT_ALLOWED;
            case NOT_IMPLEMENTED -> HttpStatus.NOT_IMPLEMENTED;
            case MQTT_UNAVAILABLE, AI_UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
            case PAYLOAD_TOO_LARGE -> HttpStatus.CONTENT_TOO_LARGE;
            case INTERNAL_ERROR -> HttpStatus.INTERNAL_SERVER_ERROR;
        };
    }

    /** employeeNo → employee_no. 요청 DTO는 snake_case JSON(@JsonNaming)이라 오류 필드 이름도 맞춘다. */
    static String snakeCase(String name) {
        return name.replaceAll("([a-z0-9])([A-Z])", "$1_$2").toLowerCase(java.util.Locale.ROOT);
    }

    private static ResponseEntity<ErrorResponse> respond(ErrorCode code, String message, List<? extends Detail> errors) {
        HttpStatus status = statusOf(code);
        return ResponseEntity.status(status).body(ErrorResponse.of(status.value(), code, message, errors));
    }
}
