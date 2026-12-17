package vip.mate.dashboard.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import vip.mate.cron.model.CronJobEntity;
import vip.mate.cron.repository.CronJobMapper;
import vip.mate.dashboard.model.CronJobRunEntity;
import vip.mate.dashboard.repository.CronJobRunMapper;
import vip.mate.workspace.conversation.ConversationAccessService;
import vip.mate.workspace.conversation.ConversationService;
import vip.mate.workspace.conversation.model.ConversationEntity;
import vip.mate.exception.MateClawException;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import java.util.List;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.any;

class CronActiveRunAuthorizationTest {
    private final CronJobRunMapper runs = mock(CronJobRunMapper.class);
    private final CronJobMapper jobs = mock(CronJobMapper.class);
    private final ConversationService conversations = mock(ConversationService.class);
    private final CronJobRunService service = new CronJobRunService(runs, jobs, new ConversationAccessService(conversations));
    private final ConversationEntity row = new ConversationEntity();
    @BeforeEach void setup() {
        var assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "audit");
        TableInfoHelper.initTableInfo(assistant, CronJobEntity.class);
        TableInfoHelper.initTableInfo(assistant, CronJobRunEntity.class);
        row.setWorkspaceId(11L); row.setUsername("alice");
        when(conversations.findByConversationId("conv")).thenReturn(row);
        when(conversations.isConversationOwner("conv", "alice")).thenReturn(true);
    }
    @Test void foreignWorkspaceIsRejectedBeforeQueryingRunsEvenForVisibleConversation() {
        assertThatThrownBy(() -> service.listActiveByConversation("conv", 22L, "alice"))
                .isInstanceOf(MateClawException.class);
        verifyNoInteractions(runs, jobs);
    }
    @Test void foreignAccountIsRejectedBeforeQueryingRuns() {
        assertThatThrownBy(() -> service.listActiveByConversation("conv", 11L, "bob"))
                .isInstanceOf(MateClawException.class);
        verifyNoInteractions(runs, jobs);
    }
    @Test void absentNewConversationReturnsEmptyWithoutQueries() {
        assertThat(service.listActiveByConversation("new", 11L, "alice")).isEmpty();
        verifyNoInteractions(runs, jobs);
    }
    @Test void onlyJobsInAuthorizedWorkspaceCanAppear() {
        CronJobRunEntity own = new CronJobRunEntity(); own.setId(1L); own.setCronJobId(10L);
        CronJobRunEntity foreign = new CronJobRunEntity(); foreign.setId(2L); foreign.setCronJobId(20L);
        when(runs.selectList(any())).thenReturn(List.of(own, foreign));
        CronJobEntity job = new CronJobEntity(); job.setId(10L); job.setWorkspaceId(11L); job.setName("own");
        when(jobs.selectList(any())).thenReturn(List.of(job));
        assertThat(service.listActiveByConversation("conv", 11L, "alice")).hasSize(1)
                .allSatisfy(r -> assertThat(r.getJobName()).isEqualTo("own"));
        ArgumentCaptor<LambdaQueryWrapper<CronJobEntity>> query = ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(jobs).selectList(query.capture());
        assertThat(query.getValue().getSqlSegment()).contains("workspace_id");
        assertThat(query.getValue().getParamNameValuePairs()).containsValue(11L);
    }
}
