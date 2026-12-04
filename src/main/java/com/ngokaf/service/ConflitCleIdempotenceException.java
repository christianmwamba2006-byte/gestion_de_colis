package com.ngokaf.service;

final class ConflitCleIdempotenceException extends RuntimeException {

    private final RuntimeException erreurPersistance;

    ConflitCleIdempotenceException(RuntimeException erreurPersistance) {
        super("Une contrainte d'unicité a été violée pendant l'insertion du mouvement.",
                erreurPersistance);
        this.erreurPersistance = erreurPersistance;
    }

    RuntimeException getErreurPersistance() {
        return erreurPersistance;
    }
}
