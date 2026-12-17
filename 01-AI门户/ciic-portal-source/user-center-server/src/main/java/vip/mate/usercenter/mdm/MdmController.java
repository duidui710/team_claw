package vip.mate.usercenter.mdm;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/integrations/mdm")
@ConditionalOnProperty(name = "user-center.mdm.enabled", havingValue = "true")
public class MdmController {
    private final MdmDirectoryIngestionService service;
    private final MdmReceiptLog receipts;
    public MdmController(MdmDirectoryIngestionService service, MdmReceiptLog receipts) { this.service = service; this.receipts = receipts; }

    @PostMapping("/organizations")
    public MdmDirectoryIngestionService.BatchResult organizations(@RequestBody JsonNode body) {
        return receive(MdmDirectoryIngestionService.Kind.ORGANIZATION, body);
    }

    @PostMapping("/persons")
    public MdmDirectoryIngestionService.BatchResult persons(@RequestBody JsonNode body) {
        return receive(MdmDirectoryIngestionService.Kind.PERSON, body);
    }

    private MdmDirectoryIngestionService.BatchResult receive(MdmDirectoryIngestionService.Kind kind, JsonNode body) {
        try {
            var result = service.receive(kind, body);
            receipts.save(kind.name(), body, 200, result.overallStatus(), result.items());
            return result;
        } catch (org.springframework.web.server.ResponseStatusException e) {
            String batch = body != null && body.path("batchId").isTextual() ? body.path("batchId").asText() : null;
            throw new MdmRequestException(batch, e.getReason(), kind.name(), body);
        }
    }
}
