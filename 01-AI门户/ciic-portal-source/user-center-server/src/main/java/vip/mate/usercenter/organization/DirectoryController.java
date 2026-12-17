package vip.mate.usercenter.organization;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.security.Principal;
import java.util.List;
import org.springframework.web.bind.annotation.*;

@RestController
public class DirectoryController {
    private final DirectoryQueryService directory;
    public DirectoryController(DirectoryQueryService directory) { this.directory=directory; }
    @GetMapping("/api/v1/directory/users")
    Object users(Principal client,@RequestParam(defaultValue="100") @Min(1) @Max(200) int limit,
                 @RequestParam(defaultValue="") @Size(max=36) String after) {
        return directory.users(client.getName(),null,limit,after);
    }
    @PostMapping("/api/v1/directory/users/batch")
    Object users(Principal client,@Valid @RequestBody Batch batch) {
        return directory.users(client.getName(),batch.ids(),200,"");
    }
    @PostMapping("/api/v1/identity/states:batch")
    Object states(Principal client,@Valid @RequestBody Batch batch) { return directory.states(client.getName(),batch.ids()); }
    @GetMapping("/api/v1/directory/orgs")
    Object orgs(Principal client,@RequestParam(defaultValue="100") @Min(1) @Max(200) int limit,
                @RequestParam(defaultValue="") @Size(max=36) String after) {
        return directory.organizations(client.getName(),limit,after);
    }
    @GetMapping("/api/v1/directory/snapshot")
    Object snapshot(Principal client,@RequestParam(required=false) String snapshotId,
                    @RequestParam(defaultValue="0") @Min(0) int offset,
                    @RequestParam(defaultValue="100") @Min(1) @Max(200) int limit) {
        return snapshotId==null?directory.createSnapshot(client.getName(),limit):directory.snapshotPage(client.getName(),snapshotId,offset,limit);
    }
    @GetMapping("/api/v1/changes")
    Object changes(Principal client,@RequestParam String cursor,@RequestParam(defaultValue="100") @Min(1) @Max(200) int limit) {
        return directory.changes(client.getName(),cursor,limit);
    }
    public record Batch(@NotNull @Size(min=1,max=200) List<@NotBlank @Size(max=36) String> ids) {}
}
