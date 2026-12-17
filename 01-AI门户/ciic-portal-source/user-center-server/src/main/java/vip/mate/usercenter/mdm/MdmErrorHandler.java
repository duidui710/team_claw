package vip.mate.usercenter.mdm;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(assignableTypes=MdmController.class)
public class MdmErrorHandler {
    private final MdmReceiptLog receipts;
    public MdmErrorHandler(MdmReceiptLog receipts) { this.receipts=receipts; }
    public record Error(String batchId,String overallStatus,String message,List<Object> items) {}
    @ExceptionHandler(MdmRequestException.class)
    ResponseEntity<Error> invalid(MdmRequestException e) {
        receipts.save(e.kind,e.body,400,"0",e.getMessage());
        return ResponseEntity.badRequest().body(new Error(e.batchId,"0",e.getMessage(),List.of()));
    }
    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<Error> malformed(HttpMessageNotReadableException e) {
        String reason="body: malformed JSON or missing request body";
        receipts.save("UNKNOWN",null,400,"0",reason);
        return ResponseEntity.badRequest().body(new Error(null,"0",reason,List.of()));
    }
}
