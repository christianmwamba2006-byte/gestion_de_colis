package com.ngokaf.service;

import java.util.List;

public record CreerRemiseRequest(
        Long colisId,
        Integer quantite,
        String nomReceptionnaire,
        String telephoneReceptionnaire,
        String observations,
        String cleIdempotence,
        List<AllocationRemiseStock> allocationsStock) {
}
