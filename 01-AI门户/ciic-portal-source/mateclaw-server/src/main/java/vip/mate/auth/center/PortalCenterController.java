package vip.mate.auth.center;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import vip.mate.common.result.R;
import vip.mate.identityclient.IdentityClient;

@RestController
@RequestMapping("/api/v1/identity")
@ConditionalOnProperty(name="mateclaw.identity.mode",havingValue="user-center")
public class PortalCenterController {
    private final IdentityClient directory;private final PortalConnectionTickets tickets;private final PortalDirectoryConsumer consumer;
    public PortalCenterController(IdentityClient directory,PortalConnectionTickets tickets,PortalDirectoryConsumer consumer){this.directory=directory;this.tickets=tickets;this.consumer=consumer;}
    @GetMapping("/users") public R<?> users(){return R.ok(directory.users());}
    @GetMapping("/organizations") public R<?> orgs(){return R.ok(directory.organizations());}
    @PostMapping("/connection-tickets") public R<?> ticket(@RequestBody Ticket request,Authentication auth,HttpServletRequest servlet,
            jakarta.servlet.http.HttpServletResponse response){
        response.setHeader("Cache-Control","no-store");return R.ok(Map.of("ticket",tickets.issue(request.purpose(),auth,servlet),"expiresIn",30));
    }
    @GetMapping("/sync") @vip.mate.workspace.core.annotation.RequireGlobalAdmin
    public R<?> sync(){return R.ok(consumer.status());}
    @PostMapping("/sync/retry") @vip.mate.workspace.core.annotation.RequireGlobalAdmin
    public org.springframework.http.ResponseEntity<?> retry(Authentication actor) {
        long now = System.currentTimeMillis();
        long next = nextRetry.get();
        if (now < next || !nextRetry.compareAndSet(next, now+30000))
            return org.springframework.http.ResponseEntity.status(429).body(R.fail(429,"请在 30 秒后重试"));
        var log = org.slf4j.LoggerFactory.getLogger(PortalCenterController.class);
        log.info("directory retry requested actor={}",actor.getName());
        consumer.retry();
        var result = consumer.status();
        log.info("directory retry finished actor={} success={}",actor.getName(),result.get("last_error")==null);
        return org.springframework.http.ResponseEntity.ok(R.ok(result));
    }
    private final java.util.concurrent.atomic.AtomicLong nextRetry = new java.util.concurrent.atomic.AtomicLong();
    public record Ticket(String purpose){}
}
