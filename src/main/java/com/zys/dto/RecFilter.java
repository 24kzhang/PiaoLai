package com.zys.dto;

import lombok.Data;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDateTime;

@Data
public class RecFilter {
    private String city;
    private Double lng;
    private Double lat;
    private Double radiusKm = 50.0;
    private Integer limit = 12;

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    private LocalDateTime from;

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    private LocalDateTime to;

    private LocalDateTime now;
    private LocalDateTime hotSince;
    private Long userId;
}
