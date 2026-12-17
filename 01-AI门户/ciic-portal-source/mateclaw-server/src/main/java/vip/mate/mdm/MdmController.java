package vip.mate.mdm;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;

/** MDM full-snapshot ingestion. Business account/permission changes are intentionally separate. */
@RestController
@RequestMapping("/api/v1/integrations/mdm")
@ConditionalOnProperty(name = "mateclaw.mdm.enabled", havingValue = "true")
public class MdmController {
    private final MdmIngestionService service;
    public MdmController(MdmIngestionService service) { this.service = service; }

    @PostMapping("/organizations")
    public MdmIngestionService.BatchResult organizations(@RequestBody JsonNode body) {
        return service.receive(MdmIngestionService.Kind.ORGANIZATION, body);
    }

    @PostMapping("/persons")
    public MdmIngestionService.BatchResult persons(@RequestBody JsonNode body) {
        return service.receive(MdmIngestionService.Kind.PERSON, body);
    }
}
