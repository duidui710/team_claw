package vip.mate.announcement.repository;

import org.apache.ibatis.annotations.*;
import java.util.List;

@Mapper
public interface AnnouncementShownMapper {
    @Select("SELECT announcement_id FROM mate_announcement_shown WHERE user_id = #{userId}")
    List<Long> shownIds(@Param("userId") Long userId);

    // The unique key is the cross-browser/cross-instance claim, not a localStorage flag.
    @Insert("INSERT INTO mate_announcement_shown (announcement_id, user_id, shown_at) VALUES (#{id}, #{userId}, #{now})")
    void claim(@Param("id") Long id, @Param("userId") Long userId, @Param("now") long now);
}
