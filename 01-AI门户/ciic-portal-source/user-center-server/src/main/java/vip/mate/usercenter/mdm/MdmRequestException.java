package vip.mate.usercenter.mdm;
import com.fasterxml.jackson.databind.JsonNode;
final class MdmRequestException extends RuntimeException {
    final String batchId, kind;
    final JsonNode body;
    MdmRequestException(String batchId, String reason, String kind, JsonNode body) {
        super(reason); this.batchId=batchId; this.kind=kind; this.body=body;
    }
}
