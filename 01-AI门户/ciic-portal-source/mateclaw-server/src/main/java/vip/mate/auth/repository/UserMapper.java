package vip.mate.auth.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.annotations.Param;
import vip.mate.auth.model.UserEntity;

/**
 * 用户 Mapper
 *
 * @author MateClaw Team
 */
@Mapper
public interface UserMapper extends BaseMapper<UserEntity> {
    @Update("UPDATE mate_user SET password = #{password}, must_change_password = FALSE, token_version = token_version + 1, update_time = CURRENT_TIMESTAMP WHERE id = #{id}")
    int replacePasswordAndRevokeTokens(@Param("id") Long id, @Param("password") String password);

    @Update("UPDATE mate_user SET enabled = #{enabled}, token_version = token_version + 1, update_time = CURRENT_TIMESTAMP WHERE id = #{id}")
    int setEnabledAndRevokeTokens(@Param("id") Long id, @Param("enabled") boolean enabled);
}
