package com.ngokaf.service;

import com.ngokaf.entity.MouvementStock;
import com.ngokaf.entity.TypeMouvement;
import com.ngokaf.repository.MouvementStockRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;

@Service
public class MouvementStockService {

    private final MouvementStockTransaction mouvementStockTransaction;
    private final MouvementStockRepository mouvementStockRepository;

    public MouvementStockService(
            MouvementStockTransaction mouvementStockTransaction,
            MouvementStockRepository mouvementStockRepository) {
        this.mouvementStockTransaction = mouvementStockTransaction;
        this.mouvementStockRepository = mouvementStockRepository;
    }

    public MouvementStock creer(
            TypeMouvement typeMouvement,
            Long colisId,
            Integer quantite,
            Long emplacementDepartId,
            Long emplacementArriveeId,
            Long operationId,
            Long remiseId,
            String cleIdempotence) {
        boolean transactionExterne = TransactionSynchronizationManager.isActualTransactionActive();
        try {
            return mouvementStockTransaction.creer(
                    typeMouvement, colisId, quantite, emplacementDepartId,
                    emplacementArriveeId, operationId, remiseId, cleIdempotence);
        } catch (ConflitCleIdempotenceException exception) {
            if (transactionExterne) {
                throw exception.getErreurPersistance();
            }
            return mouvementStockRepository.findByCleIdempotence(cleIdempotence)
                    .map(existant -> {
                        if (!correspondAuContenu(existant, typeMouvement, colisId,
                                quantite, emplacementDepartId, emplacementArriveeId,
                                operationId, remiseId)) {
                            throw new IllegalArgumentException(
                                    "La clé d'idempotence est déjà utilisée pour une autre commande.",
                                    exception.getErreurPersistance());
                        }
                        return existant;
                    })
                    .orElseThrow(exception::getErreurPersistance);
        }
    }

    public boolean sortiesDisponibles(Long colisId, Map<Long, Integer> quantitesParEmplacement) {
        return mouvementStockTransaction.sortiesDisponibles(colisId, quantitesParEmplacement);
    }

    @Transactional(readOnly = true)
    public Optional<MouvementStock> rechercherParCleIdempotence(String cleIdempotence) {
        return mouvementStockRepository.findByCleIdempotence(cleIdempotence);
    }

    static boolean correspondAuContenu(
            MouvementStock existant,
            TypeMouvement typeMouvement,
            Long colisId,
            Integer quantite,
            Long emplacementDepartId,
            Long emplacementArriveeId,
            Long operationId,
            Long remiseId) {
        return existant.getTypeMouvement() == typeMouvement
                && Objects.equals(existant.getColis().getId(), colisId)
                && Objects.equals(existant.getQuantite(), quantite)
                && Objects.equals(
                        idEmplacement(existant.getEmplacementDepart()), emplacementDepartId)
                && Objects.equals(
                        idEmplacement(existant.getEmplacementArrivee()), emplacementArriveeId)
                && Objects.equals(idOperation(existant), operationId)
                && Objects.equals(idRemise(existant), remiseId);
    }

    private static Long idEmplacement(com.ngokaf.entity.Emplacement emplacement) {
        return emplacement == null ? null : emplacement.getId();
    }

    private static Long idOperation(MouvementStock mouvement) {
        return mouvement.getOperation() == null ? null : mouvement.getOperation().getId();
    }

    private static Long idRemise(MouvementStock mouvement) {
        return mouvement.getRemise() == null ? null : mouvement.getRemise().getId();
    }
}
