package com.ciic.platform;

import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static com.ciic.platform.CapabilityModels.*;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "RUN_CAPTURE_PLAN_DB_TEST", matches = "true")
class OpenAiModelsDatabaseTest {
    private CapabilityDatabaseTest fixture;
    private OpenAiModels directory;

    @BeforeEach
    void setup() {
        fixture = new CapabilityDatabaseTest();
        fixture.setup();
        directory = new OpenAiModels(fixture.db, fixture.vault);
    }

    @Test
    void listsOnlyEffectiveModelGrantsForThisCredential() {
        var alice = application();
        var bob = application();
        var empty = application();
        var chat = model("interface-chat", "qwen-a", CapturePlans.Protocol.MODEL);
        var embeddings = model("interface-embeddings", "qwen-a", CapturePlans.Protocol.OPENAI_EMBEDDINGS);
        var other = model("interface-other", "qwen-b", CapturePlans.Protocol.MODEL);
        var pending = model("interface-pending", "qwen-pending", CapturePlans.Protocol.MODEL);
        var expired = model("interface-expired", "qwen-expired", CapturePlans.Protocol.MODEL);
        var future = model("interface-future", "qwen-future", CapturePlans.Protocol.MODEL);
        var http = new Interface("interface-http", "http", "/business", CapturePlans.Protocol.HTTP,
            fixture.up, "/echo", new Probe("POST", "{\"model\":\"not-a-model\"}", 200, true));
        revision(1, "RELEASED", chat, embeddings, other, pending, expired, future, http);
        revision(2, "DRAFT", model("interface-chat", "draft-name", CapturePlans.Protocol.MODEL));

        grant(alice.id(), "ACTIVE", chat.interfaceId(), embeddings.interfaceId(), http.interfaceId());
        grant(alice.id(), "REQUESTED", pending.interfaceId());
        String expiredGrant = grant(alice.id(), "ACTIVE", expired.interfaceId());
        String futureGrant = grant(alice.id(), "ACTIVE", future.interfaceId());
        fixture.db.update("UPDATE capability_grant SET expires_at = TIMESTAMPADD(DAY, -1, NOW()) WHERE id = ?", expiredGrant);
        fixture.db.update("UPDATE capability_grant SET valid_from = TIMESTAMPADD(DAY, 1, NOW()) WHERE id = ?", futureGrant);
        var bobGrant = grant(bob.id(), "ACTIVE", other.interfaceId());

        assertEquals(List.of("qwen-a"), ids(alice.key()));
        assertEquals(List.of("qwen-b"), ids(bob.key()));
        assertEquals(List.of(), ids(empty.key()));
        assertNull(directory.forKey(fixture.vault.generate()));

        fixture.db.update("UPDATE capability_grant SET state = 'REVOKING' WHERE id = ?", bobGrant);
        assertEquals(List.of(), ids(bob.key()));
        fixture.db.update("UPDATE capability SET status = 'OFFLINE' WHERE id = ?", fixture.cap);
        assertEquals(List.of(), ids(alice.key()));
    }

    @Test
    void publicationKeepsAnAuthorizedModelWithTheSamePublicContractVisible() {
        var caller = application();
        var stable = model("interface-kept", "kept", CapturePlans.Protocol.MODEL);
        var removed = model("interface-removed", "removed", CapturePlans.Protocol.MODEL);
        var added = model("interface-new", "new", CapturePlans.Protocol.MODEL);
        revision(1, "RELEASED", stable, removed);
        String old = fixture.db.queryForObject("SELECT active_revision_id FROM capability WHERE id=?", String.class, fixture.cap);
        var moved = new Interface(stable.interfaceId(), stable.key(), stable.path(), stable.protocol(),
                fixture.up, "/different-upstream", null).withOperation(stable.operation());
        revision(2, "RELEASING", moved, added);
        String next = fixture.db.queryForObject("SELECT id FROM capability_revision WHERE capability_id=? AND number=2",
                String.class, fixture.cap);
        String job = KeyVault.id("release");
        fixture.db.update("INSERT INTO capability_job(id,capability_id,actor_id,kind,revision_id,previous_revision_id) VALUES(?,?,?,'RELEASE',?,?)",
                job, fixture.cap, fixture.actor, next, old);
        fixture.db.update("UPDATE capability SET status='PUBLISHING',active_operation_id=? WHERE id=?", job, fixture.cap);
        var active = grant(caller.id(), "ACTIVE", stable.interfaceId(), removed.interfaceId());
        grant(caller.id(), "REQUESTED", added.interfaceId());
        assertEquals(List.of("kept"), ids(caller.key()));
        fixture.db.update("UPDATE capability_grant SET state='REVOKING' WHERE id=?", active);
        assertEquals(List.of(), ids(caller.key()));
    }

    private Interface model(String iface, String id, CapturePlans.Protocol protocol) {
        return new Interface(iface, iface, protocol.path, protocol, fixture.up, "/model", null)
            .withOperation(new OperationScope(protocol.method, "model", id));
    }

    private void revision(int number, String state, Interface... interfaces) {
        String id = KeyVault.id("revision");
        fixture.db.update("INSERT INTO capability_revision(id,capability_id,number,state,snapshot_json) VALUES(?,?,?,?,?)",
            id, fixture.cap, number, state, encode(new Snapshot(List.of(interfaces))));
        if ("RELEASED".equals(state))
            fixture.db.update("UPDATE capability SET status = 'PUBLISHED', active_revision_id = ? WHERE id = ?", id, fixture.cap);
    }

    private record Application(String id, String key) {}

    private Application application() {
        String id = KeyVault.id("app"), credential = KeyVault.id("credential"), key = fixture.vault.generate();
        fixture.db.update("INSERT INTO application(id,owner_id,name,current_credential_id) VALUES(?,?,?,?)",
            id, fixture.actor, "Directory test", credential);
        fixture.db.update("INSERT INTO credential(id,app_id,fingerprint,encrypted_value,state,generation) VALUES(?,?,?,?,'ACTIVE',1)",
            credential, id, fixture.vault.fingerprint(key), fixture.vault.encrypt(key, credential));
        return new Application(id, key);
    }

    private String grant(String app, String state, String... interfaces) {
        String id = KeyVault.id("grant");
        fixture.db.update("INSERT INTO capability_grant(id,app_id,capability_id,scope_json,state) VALUES(?,?,?,?,?)",
            id, app, fixture.cap, encode(List.of(interfaces)), state);
        return id;
    }

    private List<String> ids(String key) {
        return directory.forKey(key).stream().map(OpenAiModels.Model::id).toList();
    }
}
