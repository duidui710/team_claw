package com.ciic.platform;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.MethodArgumentNotValidException;
@RestControllerAdvice
public class ApiErrors {
 @ExceptionHandler(ApiException.class) ResponseEntity<?> known(ApiException e){return ResponseEntity.status(e.status).body(Map.of("code",e.code,"message",e.getMessage()));}
 @ExceptionHandler(DuplicateKeyException.class) ResponseEntity<?> duplicate(){return ResponseEntity.status(409).body(Map.of("code","CONFLICT","message","资源或凭证已存在"));}
 @ExceptionHandler(MethodArgumentNotValidException.class) ResponseEntity<?> invalid(){return ResponseEntity.unprocessableContent().body(Map.of("code","INVALID_INPUT","message","请求参数不符合约束"));}
 @ExceptionHandler(org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class) ResponseEntity<?> invalidParameter(){return ResponseEntity.badRequest().body(Map.of("code","INVALID_REQUEST","message","请求参数格式无效"));}
 @ExceptionHandler(HttpMessageNotReadableException.class) ResponseEntity<?> malformed(){return ResponseEntity.badRequest().body(Map.of("code","INVALID_JSON","message","请求格式无效"));}
 @ExceptionHandler({TransientDataAccessException.class,DataAccessResourceFailureException.class}) ResponseEntity<?> retry(){return ResponseEntity.status(503).header("Retry-After","1").body(Map.of("code","RETRYABLE_STORAGE_FAILURE","message","存储暂时不可用，请使用相同事件标识重试"));}
 @ExceptionHandler(Exception.class) ResponseEntity<?> internal(Exception e){
  // Preserve Spring MVC protocol errors without exposing exception details or request values.
  if(e instanceof org.springframework.web.ErrorResponse error && error.getStatusCode().is4xxClientError()){
   int status=error.getStatusCode().value();String code=switch(status){case 404->"NOT_FOUND";case 405->"METHOD_NOT_ALLOWED";case 415->"UNSUPPORTED_MEDIA_TYPE";default->"INVALID_REQUEST";};
   return ResponseEntity.status(error.getStatusCode()).headers(error.getHeaders()).body(Map.of("code",code,"message","请求地址、方法或参数不符合接口要求"));
  }
  String reference=KeyVault.id("error");LoggerFactory.getLogger(ApiErrors.class).error("Internal failure reference={} type={}",reference,e.getClass().getSimpleName());return ResponseEntity.status(500).body(Map.of("code","INTERNAL_ERROR","reference",reference,"message","内部处理失败"));}
}
