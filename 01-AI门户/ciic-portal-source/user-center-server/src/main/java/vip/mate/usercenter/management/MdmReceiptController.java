package vip.mate.usercenter.management;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.util.HtmlUtils;

@RestController
public class MdmReceiptController {
    private final JdbcTemplate jdbc;
    public MdmReceiptController(JdbcTemplate jdbc) { this.jdbc=jdbc; }
    @GetMapping(value="/api/v1/admin/mdm-receipts",produces="text/html;charset=UTF-8")
    public String page(@RequestParam(defaultValue="") String batchId,
                       @RequestParam(defaultValue="1") int page) {
        if(batchId.length()>128) throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST,"batchId too long");
        String where=batchId.isBlank()?"":" WHERE batch_id=?";
        Object[] params=batchId.isBlank()?new Object[]{}:new Object[]{batchId};
        Long count=jdbc.queryForObject("SELECT count(*) FROM uc_mdm_receipt"+where,Long.class,params);
        long pages=Math.max(1,(count+49)/50), current=Math.max(1,Math.min((long)page,pages));
        var args=new java.util.ArrayList<Object>(java.util.Arrays.asList(params)); args.add((current-1)*50);
        var rows=jdbc.queryForList("SELECT * FROM uc_mdm_receipt"+where+" ORDER BY received_at DESC,request_id DESC LIMIT 50 OFFSET ?",args.toArray());
        StringBuilder out=new StringBuilder("<!doctype html><html lang='zh-CN'><meta charset='utf-8'><title>主数据接收记录</title><style>body{font:16px system-ui;margin:32px;color:#172033}table{border-collapse:collapse;width:100%}td,th{border:1px solid #ddd;padding:10px;text-align:left}pre{white-space:pre-wrap;overflow-wrap:anywhere}input,button{padding:8px}a{margin-right:20px}</style><h1>主数据接收记录</h1><p>按批次精确查询；同批次每次请求分别记录。仅记录标识和处理结果，不记录人员报文。</p><form><label>批次 ID <input name='batchId' maxlength='128' value='");
        out.append(esc(batchId)).append("'></label> <button>查询</button></form><p>共 ").append(count).append(" 次请求</p><table><tr><th>时间 / 请求标识</th><th>批次</th><th>类型 / 接收条数</th><th>HTTP / 汇总状态</th><th>逐项结果</th></tr>");
        for(var row:rows) out.append("<tr><td>").append(esc(row.get("received_at"))).append("<br>").append(esc(row.get("request_id"))).append("</td><td>").append(esc(row.get("batch_id"))).append("</td><td>").append(esc(row.get("kind"))).append(" / ").append(esc(row.get("item_count"))).append("</td><td>").append(esc(row.get("http_status"))).append(" / ").append(esc(row.get("overall_status"))).append("</td><td><pre>").append(summary(row.get("results_json"))).append(esc(row.get("results_json"))).append("</pre></td></tr>");
        out.append("</table><p>第 ").append(current).append(" / ").append(pages).append(" 页</p>");
        String query="?batchId="+java.net.URLEncoder.encode(batchId,java.nio.charset.StandardCharsets.UTF_8)+"&amp;page=";
        if(current>1)out.append("<a href='").append(query).append(current-1).append("'>上一页</a>");
        if(current<pages)out.append("<a href='").append(query).append(current+1).append("'>下一页</a>");
        return out.append("</html>").toString();
    }
    private static String summary(Object value) {
        try {
            var results=new com.fasterxml.jackson.databind.ObjectMapper().readTree(value.toString());
            if(!results.isArray())return "";
            int created=0,updated=0,duplicate=0,older=0,failed=0;
            for(var result:results) {
                if(!"1".equals(result.path("status").asText())) { failed++; continue; }
                switch(result.path("message").asText()) {
                    case "CREATED" -> created++;
                    case "UPDATED" -> updated++;
                    case "DUPLICATE" -> duplicate++;
                    case "OLDER_IGNORED" -> older++;
                    default -> { }
                }
            }
            return "创建 "+created+" / 更新 "+updated+" / 重复 "+duplicate+" / 旧版忽略 "+older+" / 失败 "+failed+"\n";
        } catch(Exception e) { return ""; }
    }
    private static String esc(Object value){return HtmlUtils.htmlEscape(value==null?"":value.toString());}
}
