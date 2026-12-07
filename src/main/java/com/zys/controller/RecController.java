package com.zys.controller;

import com.zys.dto.RecFilter;
import com.zys.dto.Result;
import com.zys.dto.UserDTO;
import com.zys.limit.RateLimit;
import com.zys.service.RecService;
import com.zys.utils.UserHolder;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/recommend")
@RequiredArgsConstructor
public class RecController {
    private final RecService recService;

    @GetMapping
    @RateLimit(global = 800, ip = 60, user = 40)
    public Result list(RecFilter filter) {
        UserDTO user = UserHolder.getUser();
        return recService.recommend(user == null ? null : user.getId(), filter);
    }

    @PostMapping("/interaction")
    @RateLimit(global = 800, ip = 60, user = 20)
    public Result interaction(@RequestBody Interaction interaction) {
        return recService.recordTicketSignal(UserHolder.getUser().getId(), interaction.getVoucherId(), interaction.getAction());
    }

    @Data
    public static class Interaction {
        private Long voucherId;
        private String action;
    }
}
