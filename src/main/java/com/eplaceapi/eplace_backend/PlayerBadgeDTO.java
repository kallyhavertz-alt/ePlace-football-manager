package com.eplaceapi.eplace_backend;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PlayerBadgeDTO {
    private String code;
    private String title;
    private String subtitle;
    private String leagueName;
    private Integer rank;
    private String tier;
}
