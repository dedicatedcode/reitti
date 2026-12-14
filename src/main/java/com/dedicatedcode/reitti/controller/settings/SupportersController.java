package com.dedicatedcode.reitti.controller.settings;

import com.dedicatedcode.reitti.model.Role;
import com.dedicatedcode.reitti.model.security.User;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.List;
import java.util.Map;

@Controller
@RequestMapping("/settings")
public class SupportersController {

    private final boolean dataManagementEnabled;
    private final ObjectMapper objectMapper;

    public SupportersController(@Value("${reitti.data-management.enabled:false}") boolean dataManagementEnabled,
                                ObjectMapper objectMapper) {
        this.dataManagementEnabled = dataManagementEnabled;
        this.objectMapper = objectMapper;
    }

    @GetMapping("/supporters")
    @SuppressWarnings("unchecked")
    public String getPage(@AuthenticationPrincipal User user, Model model) {
        model.addAttribute("dataManagementEnabled", dataManagementEnabled);
        model.addAttribute("activeSection", "supporters");
        model.addAttribute("isAdmin", user.getRole() == Role.ADMIN);

        try {
            var data = loadSupporters();
            List<Map<String, Object>> supporters = (List<Map<String, Object>>) data.getOrDefault("supporters", List.of());
            List<Map<String, Object>> contributors = (List<Map<String, Object>>) data.getOrDefault("contributors", List.of());
            model.addAttribute("supporters", supporters);
            model.addAttribute("supportersJson", this.objectMapper.writeValueAsString(supporters));
            model.addAttribute("contributorsJson", this.objectMapper.writeValueAsString(contributors));
        } catch (IOException e) {
            model.addAttribute("supporters", List.of());
            model.addAttribute("supportersJson", "[]");
            model.addAttribute("contributorsJson", "[]");
        }

        return "settings/supporters";
    }

    private Map<String, Object> loadSupporters() throws IOException {
        var resource = new ClassPathResource("supporters.json");
        return this.objectMapper.readValue(resource.getInputStream(), new TypeReference<Map<String, Object>>() {
        });
    }
}