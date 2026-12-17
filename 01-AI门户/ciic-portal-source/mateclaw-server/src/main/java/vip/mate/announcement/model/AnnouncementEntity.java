package vip.mate.announcement.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

@Data
@TableName("mate_announcement")
public class AnnouncementEntity {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String title;
    private String content;
    private String mediaJson;
    private String status;
    private Long authorId;
    private Long createdAt;
    private Long publishedAt;
}
