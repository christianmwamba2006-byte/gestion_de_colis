package com.ngokaf.service;

import com.ngokaf.entity.RemiseColis;
import com.ngokaf.repository.MouvementStockRepository;
import com.ngokaf.repository.RemiseColisRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class RemiseColisService {

    private final RemiseColisTransaction remiseColisTransaction;
    private final RemiseColisRepository remiseColisRepository;
    private final MouvementStockRepository mouvementStockRepository;
    public RemiseColisService(
            RemiseColisTransaction remiseColisTransaction,
            RemiseColisRepository remiseColisRepository,
            MouvementStockRepository mouvementStockRepository) {
        this.remiseColisTransaction = remiseColisTransaction;
        this.remiseColisRepository = remiseColisRepository;
        this.mouvementStockRepository = mouvementStockRepository;
    }

    public ResultatRemise remettre(CreerRemiseRequest demande, String codeRetrait) {
        boolean transactionExterne =
                TransactionSynchronizationManager.isActualTransactionActive();
        try {
            return remiseColisTransaction.remettre(demande, codeRetrait);
        } catch (ConflitIdempotenceRemiseException exception) {
            if (transactionExterne) {
                throw exception.getErreurPersistance();
            }
            return recupererApresConflit(demande, exception);
        }
    }

    private ResultatRemise recupererApresConflit(
            CreerRemiseRequest demande, ConflitIdempotenceRemiseException exception) {
        remiseColisTransaction.exigerAutorisationPourRejeu(
                demande, exception.getUtilisateurId());
        RemiseColis existante = remiseColisRepository
                .findByCleIdempotence(demande.cleIdempotence())
                .orElseThrow(exception::getErreurPersistance);
        if (!remiseColisTransaction.correspondAuPayload(
                existante, demande, exception.getUtilisateurId(),
                mouvementStockRepository.findByRemise_IdOrderByDateMouvementAscIdAsc(
                        existante.getId()))) {
            throw new IllegalArgumentException(
                    "La clé d'idempotence est déjà utilisée pour une autre remise.",
                    exception.getErreurPersistance());
        }
        return ResultatRemise.reussite(existante);
    }
}
