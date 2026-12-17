package vip.mate.usercenter.mdm;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import vip.mate.usercenter.organization.VersionedDirectoryService;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class MdmDirectoryIngestionServiceTest {
    final ObjectMapper json=new ObjectMapper();
    final VersionedDirectoryService directory=mock(VersionedDirectoryService.class);
    final MdmDirectoryIngestionService service=new MdmDirectoryIngestionService(directory,new MdmProperties(true,"x".repeat(32),false,false));

    @Test void confirmedOrganizationObjectAndStatusDictionaryAreApplied() throws Exception {
        when(directory.mdmOrganization(any(),any())).thenReturn(new VersionedDirectoryService.Result("CREATED","id",1));
        var result=service.receive(MdmDirectoryIngestionService.Kind.ORGANIZATION,json.readTree("""
                {"batchId":"b1","items":[{"pkId":"o1","zzjgzsj":{"CODE":"100","name":"子公司","management_unit":"10","org_dimensions":"1","sys_status":"QYZT-QY","VERSION":1}}]}
                """));
        assertThat(result.overallStatus()).isEqualTo("1");
        verify(directory).mdmOrganization(eq(new VersionedDirectoryService.Organization("mdm:ciic","100","子公司","10","1",true,false,1L)),eq("mdm:b1"));
    }

    @Test void personUsesIamUsernameAndConfirmedCodeDictionaries() throws Exception {
        when(directory.mdmPerson(any(),any())).thenReturn(new VersionedDirectoryService.Result("CREATED","id",1));
        var result=service.receive(MdmDirectoryIngestionService.Kind.PERSON,json.readTree("""
                {"batchId":"b2","items":[{"pkId":"p1","ryzsj":{"CODE":"P1","username":"iam.zhang","name":"张三","email":"z@example.com","company":"100","department":"101","emp_status":"0145100301","sys_delete":"00900","VERSION":2}}]}
                """));
        assertThat(result.overallStatus()).isEqualTo("1");
        verify(directory).mdmPerson(eq(new VersionedDirectoryService.Person("mdm:ciic","P1","iam.zhang","张三","z@example.com","100","101",true,false,2L)),eq("mdm:b2"));
    }

    @Test void chineseDeleteCodeMarksPersonDeletedAndDisablesAccount() throws Exception {
        when(directory.mdmPerson(any(),any())).thenReturn(new VersionedDirectoryService.Result("CREATED","id",2));
        var result=service.receive(MdmDirectoryIngestionService.Kind.PERSON,json.readTree("""
                {"batchId":"b3","items":[{"pkId":"p2","ryzsj":{"CODE":"P2","username":"iam.li","name":"李四","email":"l@example.com","company":"100","department":"101","emp_status":"0145100301","sys_delete":"是","VERSION":2}}]}
                """));
        assertThat(result.overallStatus()).isEqualTo("1");
        verify(directory).mdmPerson(eq(new VersionedDirectoryService.Person("mdm:ciic","P2","iam.li","李四","l@example.com","100","101",false,true,2L)),eq("mdm:b3"));
    }

    @Test void inactiveEmploymentStatusDisablesAccountWithoutDeleting() throws Exception {
        when(directory.mdmPerson(any(),any())).thenReturn(new VersionedDirectoryService.Result("UPDATED","id",3));
        var result=service.receive(MdmDirectoryIngestionService.Kind.PERSON,json.readTree("""
                {"batchId":"b4","items":[{"pkId":"p3","ryzsj":{"CODE":"P3","username":"iam.wang","name":"王五","email":"w@example.com","company":"100","department":"101","emp_status":"0145000001","sys_delete":"00900","VERSION":3}}]}
                """));
        assertThat(result.overallStatus()).isEqualTo("1");
        verify(directory).mdmPerson(eq(new VersionedDirectoryService.Person("mdm:ciic","P3","iam.wang","王五","w@example.com","100","101",false,false,3L)),eq("mdm:b4"));
    }

    @Test void unknownEmploymentStatusFailsTheItemOnly() throws Exception {
        var result=service.receive(MdmDirectoryIngestionService.Kind.PERSON,json.readTree("""
                {"batchId":"b5","items":[{"pkId":"p4","ryzsj":{"CODE":"P4","username":"iam.zhao","name":"赵六","email":"z@example.com","company":"100","department":"101","emp_status":"0145zz","sys_delete":"00900","VERSION":4}}]}
                """));
        assertThat(result.overallStatus()).isEqualTo("0");
        assertThat(result.items().getFirst().status()).isEqualTo("0");
        assertThat(result.items().getFirst().message()).contains("Unknown emp_status");
        verifyNoInteractions(directory);
    }

    @Test void versionLongerThanNineteenDigitsIsRejected() throws Exception {
        var result=service.receive(MdmDirectoryIngestionService.Kind.PERSON,json.readTree("""
                {"batchId":"b6","items":[{"pkId":"p5","ryzsj":{"CODE":"P5","username":"iam.sun","name":"孙七","email":"s@example.com","company":"100","department":"101","emp_status":"0145100301","sys_delete":"00900","VERSION":"12345678901234567890"}}]}
                """));
        assertThat(result.overallStatus()).isEqualTo("0");
        assertThat(result.items().getFirst().status()).isEqualTo("0");
        assertThat(result.items().getFirst().message()).contains("Invalid VERSION");
        verifyNoInteractions(directory);
    }

    @Test void chineseAndLowercaseOrgStatusAreNormalized() throws Exception {
        when(directory.mdmOrganization(any(),any())).thenReturn(new VersionedDirectoryService.Result("CREATED","id",1));
        var result=service.receive(MdmDirectoryIngestionService.Kind.ORGANIZATION,json.readTree("""
                {"batchId":"b7","items":[
                    {"pkId":"o2","zzjgzsj":{"CODE":"101","name":"停用部门","management_unit":"10","org_dimensions":"1","sys_status":"停用","VERSION":1}},
                    {"pkId":"o3","zzjgzsj":{"CODE":"102","name":"小写部门","management_unit":"10","org_dimensions":"1","sys_status":"qyzt-qy","VERSION":1}}
                ]}
                """));
        assertThat(result.overallStatus()).isEqualTo("1");
        verify(directory).mdmOrganization(eq(new VersionedDirectoryService.Organization("mdm:ciic","101","停用部门","10","1",false,false,1L)),eq("mdm:b7"));
        verify(directory).mdmOrganization(eq(new VersionedDirectoryService.Organization("mdm:ciic","102","小写部门","10","1",true,false,1L)),eq("mdm:b7"));
    }

    private com.fasterxml.jackson.databind.node.ObjectNode personItem(String id) throws Exception {
        var item = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree("""
            {"pkId":"placeholder","ryzsj":{"CODE":"P1","name":"Test","company":"100",
            "department":"101","emp_status":"0145100301","VERSION":1}}
            """);
        item.put("pkId", id);
        return item;
    }

    @Test void identicalRetriesWithinBatchAreWrittenOnce() throws Exception {
        when(directory.mdmPerson(any(),any())).thenReturn(new VersionedDirectoryService.Result("CREATED","id",1));
        var body = json.createObjectNode().put("batchId", "retry");
        var item = personItem("p1");
        body.putArray("items").add(item).add(item.deepCopy()).add(item.deepCopy());
        var result = service.receive(MdmDirectoryIngestionService.Kind.PERSON, body);
        assertThat(result.overallStatus()).isEqualTo("1");
        assertThat(result.items()).hasSize(1);
        verify(directory).mdmPerson(any(), eq("mdm:retry"));
    }

    @Test void lateConflictNeverWritesConflictedPersonButOtherItemsProceed() throws Exception {
        when(directory.mdmPerson(any(),any())).thenReturn(new VersionedDirectoryService.Result("CREATED","id",1));
        var body = json.createObjectNode().put("batchId", "conflict");
        var first = personItem("p1");
        var changed = first.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) changed.get("ryzsj")).put("name", "Changed");
        var other = personItem("p2");
        ((com.fasterxml.jackson.databind.node.ObjectNode) other.get("ryzsj")).put("CODE", "P2");
        body.putArray("items").add(first).add(other).add(changed).add(first.deepCopy());
        var result = service.receive(MdmDirectoryIngestionService.Kind.PERSON, body);
        assertThat(result.overallStatus()).isEqualTo("0");
        assertThat(result.items()).hasSize(2);
        assertThat(result.items().getFirst().message()).contains("Conflicting content");
        assertThat(result.items().get(1).status()).isEqualTo("1");
        verify(directory).mdmPerson(org.mockito.ArgumentMatchers.argThat(p -> p.code().equals("P2")), any());
        org.mockito.Mockito.verifyNoMoreInteractions(directory);
    }

    @Test void repeatedInvalidPersonDoesNotBlockValidPerson() throws Exception {
        when(directory.mdmPerson(any(),any())).thenReturn(new VersionedDirectoryService.Result("DUPLICATE","id",1));
        var body = json.createObjectNode().put("batchId", "reported");
        var invalid = personItem("p1");
        ((com.fasterxml.jackson.databind.node.ObjectNode) invalid.get("ryzsj")).put("emp_status", "");
        body.putArray("items").add(invalid).add(personItem("p2")).add(invalid.deepCopy()).add(invalid.deepCopy());
        var result = service.receive(MdmDirectoryIngestionService.Kind.PERSON, body);
        assertThat(result.items()).hasSize(2);
        assertThat(result.items().getFirst().message()).isEqualTo("Missing emp_status");
        assertThat(result.items().get(1).message()).isEqualTo("DUPLICATE");
        verify(directory).mdmPerson(any(), any());
    }
}
