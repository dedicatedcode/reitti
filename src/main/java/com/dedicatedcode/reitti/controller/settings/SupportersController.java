package com.dedicatedcode.reitti.controller.settings;

import com.dedicatedcode.reitti.model.Role;
import com.dedicatedcode.reitti.model.security.User;
import com.dedicatedcode.reitti.service.SupportersService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import tools.jackson.databind.ObjectMapper;

@Controller
@RequestMapping("/settings")
public class SupportersController {

    private final boolean dataManagementEnabled;
    private final SupportersService supportersService;
    private final ObjectMapper objectMapper;

    public SupportersController(@Value("${reitti.data-management.enabled:false}") boolean dataManagementEnabled,
                                SupportersService supportersService,
                                ObjectMapper objectMapper) {
        this.dataManagementEnabled = dataManagementEnabled;
        this.supportersService = supportersService;
        this.objectMapper = objectMapper;
    }

    @GetMapping("/supporters")
    public String getPage(@AuthenticationPrincipal User user, Model model) {
        model.addAttribute("dataManagementEnabled", dataManagementEnabled);
        model.addAttribute("activeSection", "supporters");
        model.addAttribute("isAdmin", user.getRole() == Role.ADMIN);

        SupportersService.SupportersData data = supportersService.load();
        model.addAttribute("supporters", data.supporters());
        model.addAttribute("contributors", data.contributors());
        model.addAttribute("supportersJson", toSafeInlineJson(data.supporters()));
        model.addAttribute("contributorsJson", toSafeInlineJson(data.contributors()));

        return "settings/supporters";
    }

    /**
     * Serialize for embedding in an inline Thymeleaf {@code <script>} block. The current template
     * uses the unescaped {@code /*[(${...})]*&#47;} form so the raw {@code <} characters have to be
     * escaped as {@code \u003C}: the JSON stays valid, the running application parses the original
     * value back, and a malicious payload can no longer close the script tag or start an HTML comment.
     */
    private String toSafeInlineJson(Object value) {
        try {
            return this.objectMapper.writeValueAsString(value).replace("<", "\\u003C");
        } catch (Exception e) {
            return "[]";
        }
    }
}
