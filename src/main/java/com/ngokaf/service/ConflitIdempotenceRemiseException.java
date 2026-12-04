package com.ngokaf.service;

final class ConflitIdempotenceRemiseException extends RuntimeException {

    private final RuntimeException erreurPersistance;
    private final Long utilisateurId;

    ConflitIdempotenceRemiseException(
            RuntimeException erreurPersistance, Long utilisateurId) {
        super("Une contrainte d'unicité de clé de remise a été violée.",
                erreurPersistance);
        this.erreurPersistance = erreurPersistance;
        this.utilisateurId = utilisateurId;
    }

    RuntimeException getErreurPersistance() {
        return erreurPersistance;
    }

    Long getUtilisateurId() {
        return utilisateurId;
    }
}
