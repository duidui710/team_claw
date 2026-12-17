package vip.mate.usercenter.mdm;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.LinkedHashMap;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import vip.mate.identityclient.mdm.MdmFieldNormalizer;
import vip.mate.usercenter.organization.VersionedDirectoryService;

/** Converts the confirmed OA MDM envelope into the user center's normalized directory. */
@Service
@ConditionalOnProperty(name = "user-center.mdm.enabled", havingValue = "true")
public class MdmDirectoryIngestionService {
    enum Kind { ORGANIZATION("zzjgzsj"), PERSON("ryzsj"); final String entity; Kind(String entity) { this.entity = entity; } }
    public record ItemResult(String pkId, String status, String message) {}
    public record BatchResult(String batchId, String overallStatus, List<ItemResult> items) {}

    private static final String SOURCE = "mdm:ciic";
    private final VersionedDirectoryService directory;
    private final MdmProperties properties;
    public MdmDirectoryIngestionService(VersionedDirectoryService directory, MdmProperties properties) {
        this.directory = directory; this.properties = properties;
    }

    public BatchResult receive(Kind kind, JsonNode body) {
        String batchId;
        if (body == null || !body.isObject()) throw badRequest("body: expected JSON object");
        try { batchId = text(body, "batchId", true, 128); }
        catch (IllegalArgumentException e) { throw badRequest(e.getMessage()); }
        JsonNode items = body.get("items");
        if (items == null || !items.isArray() || items.isEmpty() || items.size() > 500) {
            throw badRequest("items must contain 1 to 500 records");
        }
        // Inspect the entire batch before writing: a later conflict must not partially apply.
        var uniqueItems = new LinkedHashMap<String, JsonNode>();
        var conflicts = new HashSet<String>();
        int index = 0;
        for (JsonNode item : items) {
            index++;
            try {
                String id = text(item, "pkId", true, 128);
                JsonNode previous = uniqueItems.putIfAbsent(id, item);
                if (previous != null && !previous.equals(item)) conflicts.add(id);
            } catch (IllegalArgumentException e) { throw badRequest("items[" + (index - 1) + "].pkId: " + e.getMessage()); }
        }
        var results = new ArrayList<ItemResult>();
        for (var entry : uniqueItems.entrySet()) {
            String pkId = entry.getKey();
            JsonNode item = entry.getValue();
            if (conflicts.contains(pkId)) {
                results.add(new ItemResult(pkId, "0", "Conflicting content for duplicate pkId in batch"));
                continue;
            }
            try {
                VersionedDirectoryService.Result result = persist(kind, item, batchId);
                results.add(new ItemResult(pkId, "1", result.outcome()));
            } catch (IllegalArgumentException e) {
                results.add(new ItemResult(pkId, "0", e.getMessage()));
            } catch (DataAccessException e) {
                results.add(new ItemResult(pkId, "0", "Storage conflict or failure; retry this item"));
            } catch (ResponseStatusException e) {
                results.add(new ItemResult(pkId, "0", e.getReason()));
            }
        }
        return new BatchResult(batchId, results.stream().allMatch(r -> "1".equals(r.status())) ? "1" : "0", results);
    }

    private VersionedDirectoryService.Result persist(Kind kind, JsonNode item, String batchId) {
        JsonNode data = item.get(kind.entity);
        if (data == null || !data.isObject()) throw new IllegalArgumentException("Missing " + kind.entity);
        long version = version(data);
        String actor = "mdm:" + batchId;
        if (kind == Kind.ORGANIZATION) {
            // 码值归一化与门户共用 MdmFieldNormalizer：同一份报文两侧解析结果一致。
            boolean active = MdmFieldNormalizer.orgActive(text(data, "sys_status", true, 32));
            return directory.mdmOrganization(new VersionedDirectoryService.Organization(SOURCE,
                    text(data, "CODE", true, 100), text(data, "name", true, 200),
                    text(data, "management_unit", false, 100), text(data, "org_dimensions", true, 100),
                    active, false, version, text(data, "org_category", false, 2)), actor);
        }
        String deletionStatus = text(data, "sys_delete", false, 32);
        boolean deleted = deletionStatus != null && MdmFieldNormalizer.personDeleted(deletionStatus);
        boolean employed = MdmFieldNormalizer.personEmployed(text(data, "emp_status", true, 32));
        return directory.mdmPerson(new VersionedDirectoryService.Person(SOURCE,
                text(data, "CODE", true, 100), text(data, "username", false, 100),
                text(data, "name", true, 200), text(data, "email", false, 254),
                text(data, "company", true, 100), text(data, "department", true, 100),
                !deleted && employed, deleted, version), actor);
    }

    private long version(JsonNode data) {
        JsonNode value = data.get("VERSION");
        if (value == null || value.isNull() || value.asText().isBlank()) {
            if (properties.requireVersion()) throw new IllegalArgumentException("Missing VERSION");
            return 0;
        }
        return MdmFieldNormalizer.parseVersion(value.asText());
    }

    private static String text(JsonNode node, String field, boolean required, int max) {
        JsonNode value = node == null ? null : node.get(field);
        if (value == null || value.isNull() || value.asText().isBlank()) {
            if (required) throw new IllegalArgumentException("Missing " + field);
            return null;
        }
        if (!value.isTextual() || value.textValue().length() > max) throw new IllegalArgumentException("Invalid text field: " + field);
        return value.textValue().trim();
    }
    private static ResponseStatusException badRequest(String message) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, message); }
}
