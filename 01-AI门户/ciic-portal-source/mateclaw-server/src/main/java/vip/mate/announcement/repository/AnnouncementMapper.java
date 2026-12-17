package vip.mate.announcement.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import vip.mate.announcement.model.AnnouncementEntity;
import java.util.List;

@Mapper
public interface AnnouncementMapper extends BaseMapper<AnnouncementEntity> {
    @Select("SELECT a.* FROM mate_announcement a WHERE a.status = 'PUBLISHED' AND NOT EXISTS "
            + "(SELECT 1 FROM mate_announcement_shown s WHERE s.announcement_id = a.id AND s.user_id = #{userId}) "
            + "ORDER BY a.published_at DESC, a.id DESC LIMIT 50")
    List<AnnouncementEntity> pending(@Param("userId") Long userId);
}
