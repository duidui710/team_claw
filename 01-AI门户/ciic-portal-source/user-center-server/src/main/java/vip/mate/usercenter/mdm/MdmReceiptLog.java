package vip.mate.usercenter.mdm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class MdmReceiptLog {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    public MdmReceiptLog(JdbcTemplate jdbc, ObjectMapper json) { this.jdbc=jdbc; this.json=json; }
    public void save(String kind, JsonNode body, int http, String status, Object results) {
        String batch=body!=null && body.path("batchId").isTextual() ? body.path("batchId").asText() : null;
        if(batch!=null && batch.length()>128) batch=null;
        int count=body!=null && body.path("items").isArray() ? body.path("items").size() : 0;
        try {
            // Store only integration identifiers and outcomes, never the personnel payload.
            jdbc.update("INSERT INTO uc_mdm_receipt(request_id,batch_id,kind,item_count,http_status,overall_status,results_json) VALUES (?,?,?,?,?,?,?)",
                UUID.randomUUID().toString(),batch,kind,count,http,status,json.writeValueAsString(withSourceIdentifiers(kind, body, results)));
        } catch(Exception e) {
            // A receipt failure must not turn an already committed directory update into an HTTP failure.
            org.slf4j.LoggerFactory.getLogger(MdmReceiptLog.class).error("MDM receipt persistence failed; kind={}, http={}",kind,http);
        }
    }

    private JsonNode withSourceIdentifiers(String kind, JsonNode body, Object results) {
        JsonNode stored = json.valueToTree(results);
        String entity = "ORGANIZATION".equals(kind) ? "zzjgzsj" : "PERSON".equals(kind) ? "ryzsj" : null;
        if (entity == null || stored == null || !stored.isArray() || body == null || !body.path("items").isArray()) return stored;
        var byPk = new java.util.HashMap<String, java.util.LinkedHashSet<JsonNode>>();
        for (JsonNode item : body.path("items")) {
            JsonNode pk = item.path("pkId"), data = item.path(entity);
            if (!pk.isTextual()) continue;
            var identifiers = json.createObjectNode();
            JsonNode code = data.path("CODE"), version = data.path("VERSION");
            if (code.isTextual() && !code.asText().isBlank() && code.asText().length() <= 100)
                identifiers.put("CODE", code.asText().trim());
            if ((version.isTextual() || version.isIntegralNumber()) && version.asText().matches("[0-9]{1,19}"))
                identifiers.put("VERSION", version.asText());
            if (!identifiers.isEmpty()) byPk.computeIfAbsent(pk.asText().trim(), ignored -> new java.util.LinkedHashSet<>()).add(identifiers);
        }
        for (JsonNode result : stored) {
            if (result instanceof com.fasterxml.jackson.databind.node.ObjectNode record) {
                var identifiers = byPk.get(record.path("pkId").asText());
                if (identifiers != null) {
                    var sources = record.putArray("sourceRecords");
                    identifiers.forEach(sources::add);
                }
            }
        }
        return stored;
    }
}
