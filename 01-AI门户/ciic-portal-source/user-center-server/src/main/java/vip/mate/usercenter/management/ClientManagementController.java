package vip.mate.usercenter.management;

import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.security.Principal;
import java.util.List;
import org.springframework.web.bind.annotation.*;
import vip.mate.usercenter.application.ClientManagement;

@RestController
@RequestMapping("/api/v1/admin/applications")
public class ClientManagementController {
    private final ClientManagement clients;
    public ClientManagementController(ClientManagement clients){this.clients=clients;}
    @GetMapping List<ClientManagement.View> list(HttpServletResponse response){response.setHeader("Cache-Control","no-store");return clients.list();}
    @GetMapping("/{id}") ClientManagement.View get(@PathVariable String id,HttpServletResponse response){response.setHeader("Cache-Control","no-store");return clients.get(id);}
    @PostMapping ClientManagement.Issued create(@Valid @RequestBody ClientManagement.Create input,Principal actor,HttpServletResponse response){response.setHeader("Cache-Control","no-store");return clients.create(input,actor.getName());}
    @PutMapping("/{id}") ClientManagement.View edit(@PathVariable String id,@Valid @RequestBody ClientManagement.Edit input,Principal actor){return clients.edit(id,input,actor.getName());}
    @PatchMapping("/{id}/status") ClientManagement.View status(@PathVariable String id,@Valid @RequestBody ClientManagement.Status input,Principal actor){return clients.status(id,input,actor.getName());}
    @PostMapping("/{id}/secret:rotate") ClientManagement.Issued rotate(@PathVariable String id,@Valid @RequestBody ClientManagement.Rotate input,Principal actor,HttpServletResponse response){response.setHeader("Cache-Control","no-store");return clients.rotate(id,input,actor.getName());}
}
