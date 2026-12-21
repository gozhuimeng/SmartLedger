package com.javawork.SmartLedger.common;

import java.util.NoSuchElementException;

import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.validation.BindException;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice
public class GlobalExceptionHandler {

	private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

	@ExceptionHandler(BizException.class)
	public ResponseEntity<Result<Void>> handleBizException(BizException ex) {
		HttpStatus status = HttpStatus.resolve(ex.getCode());
		if (status == null) {
			status = HttpStatus.BAD_REQUEST;
		}
		return ResponseEntity.status(status).body(Result.error(ex.getCode(), ex.getMessage()));
	}

	@ExceptionHandler(MethodArgumentNotValidException.class)
	public ResponseEntity<Result<Void>> handleMethodArgumentNotValid(MethodArgumentNotValidException ex) {
		return badRequest(firstMessage(ex.getBindingResult()));
	}

	@ExceptionHandler(BindException.class)
	public ResponseEntity<Result<Void>> handleBindException(BindException ex) {
		return badRequest(firstMessage(ex.getBindingResult()));
	}

	@ExceptionHandler(ConstraintViolationException.class)
	public ResponseEntity<Result<Void>> handleConstraintViolation(ConstraintViolationException ex) {
		String message = ex.getConstraintViolations().stream().findFirst()
			.map((v) -> v.getMessage())
			.orElse("请求参数错误");
		return badRequest(message);
	}

	@ExceptionHandler({ HttpMessageNotReadableException.class, MissingServletRequestParameterException.class,
			MethodArgumentTypeMismatchException.class })
	public ResponseEntity<Result<Void>> handleBadRequest(Exception ex) {
		return badRequest("请求参数格式错误");
	}

	@ExceptionHandler(AccessDeniedException.class)
	public ResponseEntity<Result<Void>> handleAccessDenied(AccessDeniedException ex) {
		return ResponseEntity.status(HttpStatus.FORBIDDEN)
			.body(Result.error(ErrorCode.FORBIDDEN.getCode(), "无权执行该操作"));
	}

	@ExceptionHandler(NoSuchElementException.class)
	public ResponseEntity<Result<Void>> handleNoSuchElement(NoSuchElementException ex) {
		return ResponseEntity.status(HttpStatus.NOT_FOUND)
			.body(Result.error(ErrorCode.NOT_FOUND.getCode(), "资源不存在"));
	}

	@ExceptionHandler(Exception.class)
	public ResponseEntity<Result<Void>> handleUnexpected(Exception ex) {
		log.error("Unhandled exception", ex);
		return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
			.body(Result.error(ErrorCode.INTERNAL_ERROR.getCode(), "服务器内部错误"));
	}

	private ResponseEntity<Result<Void>> badRequest(String message) {
		return ResponseEntity.status(HttpStatus.BAD_REQUEST)
			.body(Result.error(ErrorCode.BAD_REQUEST.getCode(), message));
	}

	private String firstMessage(BindingResult bindingResult) {
		return bindingResult.getFieldErrors().stream().findFirst()
			.map((error) -> error.getDefaultMessage() == null ? "请求参数错误" : error.getDefaultMessage())
			.orElse("请求参数错误");
	}

}
