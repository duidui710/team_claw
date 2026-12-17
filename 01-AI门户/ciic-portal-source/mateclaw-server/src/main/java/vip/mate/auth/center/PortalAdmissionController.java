package vip.mate.auth.center;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import vip.mate.common.result.R;
import vip.mate.workspace.core.annotation.RequireGlobalAdmin;

@RestController
@RequestMapping("/api/v1/identity/admissions")
@ConditionalOnProperty(name="mateclaw.identity.mode",havingValue="user-center")
public class PortalAdmissionController {
    private final PortalAdmissions admissions;
    public PortalAdmissionController(PortalAdmissions admissions){this.admissions=admissions;}
    @GetMapping @RequireGlobalAdmin
    public R<?> list(Authentication actor,@RequestParam(required=false) String after,@RequestParam(defaultValue="100") int limit) {
        return R.ok(admissions.list(actor,after,limit));
    }
    @PutMapping("/{centerId}") @RequireGlobalAdmin
    public R<?> set(Authentication actor,@PathVariable String centerId,@RequestBody Change change) {
        return R.ok(admissions.set(actor,centerId,change.admitted()));
    }
    @ExceptionHandler(PortalAdmissions.Rejected.class)
    public ResponseEntity<?> rejected(PortalAdmissions.Rejected error){return ResponseEntity.status(error.status()).body(R.fail(error.status(),error.getMessage()));}
    public record Change(Boolean admitted){}
}
