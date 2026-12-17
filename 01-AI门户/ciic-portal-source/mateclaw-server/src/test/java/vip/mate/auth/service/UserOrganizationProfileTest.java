package vip.mate.auth.service;

import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import vip.mate.auth.model.UserEntity;
import vip.mate.auth.repository.UserMapper;
import vip.mate.exception.MateClawException;
import com.fasterxml.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class UserOrganizationProfileTest {
    private final UserMapper mapper = mock(UserMapper.class);
    private final BCryptPasswordEncoder encoder = mock(BCryptPasswordEncoder.class);
    private final PasswordPolicy policy = mock(PasswordPolicy.class);
    private final AuthService service = new AuthService(mapper, encoder, policy, mock(AuthSessionStore.class));

    private UserEntity user() {
        UserEntity user = new UserEntity();
        user.setUsername("employee");
        user.setPassword("Test-2026-password");
        when(mapper.selectCount(any())).thenReturn(0L);
        when(encoder.encode(any())).thenReturn("hash");
        return user;
    }

    @Test
    void persistsTrimmedDepartmentAndPositionWithoutGrantingAdmin() {
        UserEntity user = user();
        user.setDepartment("  技术部  ");
        user.setJobTitle(" 部门经理 ");
        UserEntity result = service.createUser(user);
        verify(mapper).insert(user);
        assertThat(result.getDepartment()).isEqualTo("技术部");
        assertThat(result.getJobTitle()).isEqualTo("部门经理");
        assertThat(result.getRole()).isEqualTo("user");
        assertThat(result.getPassword()).isNull();
    }

    @Test
    void keepsOldClientsCompatibleWithAbsentOrBlankFields() {
        UserEntity user = user();
        user.setDepartment("   ");
        service.createUser(user);
        assertThat(user.getDepartment()).isNull();
        assertThat(user.getJobTitle()).isNull();
        verify(mapper).insert(user);
    }

    @Test
    void rejectsOverlongDepartmentBeforeInsert() {
        UserEntity user = user();
        user.setDepartment("部".repeat(101));
        assertThatThrownBy(() -> service.createUser(user)).isInstanceOf(MateClawException.class);
        verify(mapper, never()).insert(any(UserEntity.class));
    }

    @Test
    void rejectsOverlongPositionBeforeInsert() {
        UserEntity user = user();
        user.setJobTitle("职".repeat(101));
        assertThatThrownBy(() -> service.createUser(user)).isInstanceOf(MateClawException.class);
        verify(mapper, never()).insert(any(UserEntity.class));
    }

    @Test
    void serializesProfileButNotPassword() throws Exception {
        UserEntity user = user();
        user.setDepartment("技术部");
        user.setJobTitle("工程师");
        String json = new ObjectMapper().writeValueAsString(user);
        assertThat(json).contains("技术部", "工程师").doesNotContain("password", "Test-2026-password");
    }
}
