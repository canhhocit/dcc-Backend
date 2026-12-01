package com.dcc.vm.dto;

public record VmServiceDto(
        String unit,
        String loadState,
        String activeState,
        String subState,
        String description
) {
}
