package com.zys.dto;

import lombok.Data;

import java.time.LocalDateTime;

@Data
public class RecSignal {
    private Long shopId;
    private String category;
    private LocalDateTime happenedAt;
    private double weight;
}
