package com.zys.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.Set;

@Data
public class RecItem {
    private Long voucherId;
    private Long shopId;
    private String title;
    private String venue;
    private String address;
    private String images;
    private String city;
    private String category;
    private String eventKey;
    private Long payValue;
    private Integer stock;
    private LocalDateTime startsAt;
    private LocalDateTime endsAt;
    private LocalDateTime saleBegin;
    private LocalDateTime saleEnd;
    private Double distanceKm;
    private Set<String> reasons = new LinkedHashSet<>();

    @JsonIgnore
    private LocalDateTime listedAt;

    @JsonIgnore
    private long sales;

    @JsonIgnore
    private double score;
}
