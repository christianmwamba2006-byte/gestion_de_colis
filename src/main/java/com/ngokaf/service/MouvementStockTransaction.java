package com.ngokaf.service;

import com.ngokaf.entity.*;
import com.ngokaf.repository.ColisRepository;
import com.ngokaf.repository.EmplacementRepository;
import com.ngokaf.repository.MouvementStockRepository;
import com.ngokaf.security.CurrentUtilisateurService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

@Service
public class MouvementStockTransaction {

    @PersistenceContext
    private EntityManager entityManager;

    private final ColisRepository colisRepository;
    private final EmplacementRepository emplacementRepository;
    private final MouvementStockRepository mouvementStockRepository;
    private final CurrentUtilisateurService currentUtilisateurService;
    private final AffectationService affectationService;
    private final Clock clock;

    public MouvementStockTransaction(
            ColisRepository colisRepository,
            EmplacementRepository emplacementRepository,
            MouvementStockRepository mouvementStockRepository,
            CurrentUtilisateurService currentUtilisateurService,
            AffectationService affectationService,
            Clock clock) {
        this.colisRepository = colisRepository;
        this.emplacementRepository = emplacementRepository;
        this.mouvementStockRepository = mouvementStockRepository;
        this.currentUtilisateurService = currentUtilisateurService;
        this.affectationService = affectationService;
        this.clock = clock;
    }

    @Transactional
    public MouvementStock creer(
            TypeMouvement typeMouvement,
            Long colisId,
            Integer quantite,
            Long emplacementDepartId,
            Long emplacementArriveeId,
            Long operationId,
            Long remiseId,
            String cleIdempotence) {
        Utilisateur acteur = currentUtilisateurService.requireAuthenticatedUtilisateur();
        validerCleIdempotence(cleIdempotence);

        Optional<MouvementStock> mouvementExistant =
                mouvementStockRepository.findByCleIdempotence(cleIdempotence);
        if (mouvementExistant.isPresent()) {
            affectationService.exigerAffectationPourConsultation(
                    "AGENT_STOCK", agenceIdMouvement(mouvementExistant.get()));
            return retournerSiMemeCommande(mouvementExistant.get(), typeMouvement,
                    colisId, quantite, emplacementDepartId, emplacementArriveeId,
                    operationId, remiseId);
        }

        validerCommande(typeMouvement, colisId, quantite,
                emplacementDepartId, emplacementArriveeId);
        Colis colis = colisRepository.findByIdForUpdate(colisId)
                .orElseThrow(() -> new EntityNotFoundException("Colis introuvable."));
        verifierUniteTerminale(colisId);

        Map<Long, Emplacement> emplacementsVerrouilles = verrouillerEmplacements(
                emplacementDepartId, emplacementArriveeId);
        Emplacement depart = emplacementDepartId == null
                ? null : emplacementsVerrouilles.get(emplacementDepartId);
        Emplacement arrivee = emplacementArriveeId == null
                ? null : emplacementsVerrouilles.get(emplacementArriveeId);
        validerEmplacements(typeMouvement, depart, arrivee);

        mouvementExistant = mouvementStockRepository.findByCleIdempotence(cleIdempotence);
        if (mouvementExistant.isPresent()) {
            affectationService.exigerAffectationPourConsultation(
                    "AGENT_STOCK", agenceIdMouvement(mouvementExistant.get()));
            return retournerSiMemeCommande(mouvementExistant.get(), typeMouvement,
                    colisId, quantite, emplacementDepartId, emplacementArriveeId,
                    operationId, remiseId);
        }

        boolean sortieTransportCandidate = typeMouvement == TypeMouvement.SORTIE
                && operationId != null
                && remiseId == null;
        Long agenceMouvementId = agenceIdMouvement(typeMouvement, depart, arrivee);
        if (sortieTransportCandidate) {
            affectationService.exigerAffectationPourConsultation(
                    "AGENT_STOCK", agenceMouvementId);
        } else {
            affectationService.exigerAffectationOperationnelle(
                    "AGENT_STOCK", agenceMouvementId);
        }
        OperationColis operation = operationId == null
                ? null : requireEntity(OperationColis.class, operationId, "Opération Transport");
        RemiseColis remise = remiseId == null
                ? null : requireEntity(RemiseColis.class, remiseId, "Remise");
        verifierAgenceOperationSortie(typeMouvement, operation, depart);
        boolean sortieTransportValide = sortieTransportCandidate
                && estSortieTransportValide(
                        operation, remise, colisId, quantite, depart, acteur);
        if (sortieTransportCandidate && !sortieTransportValide) {
            affectationService.exigerAffectationOperationnelle(
                    "AGENT_STOCK", agenceMouvementId);
        }
        verifierReferences(colisId, operation, remise);
        verifierSoldesEtQuantite(colis, typeMouvement, quantite, depart, arrivee);

        MouvementStock mouvement = new MouvementStock(
                quantite, typeMouvement, null, colis, acteur, depart, arrivee,
                operation, remise, cleIdempotence, LocalDateTime.now(clock));
        try {
            mouvementStockRepository.save(mouvement);
            entityManager.flush();
        } catch (RuntimeException exception) {
            if (estViolationUnique(exception)) {
                throw new ConflitCleIdempotenceException(exception);
            }
            throw exception;
        }
        return mouvement;
    }

    private void verifierAgenceOperationSortie(
            TypeMouvement typeMouvement, OperationColis operation, Emplacement depart) {
        if (typeMouvement != TypeMouvement.SORTIE || operation == null
                || (operation.getTypeOperation() != TypeOperation.EMBARQUEMENT
                && operation.getTypeOperation() != TypeOperation.REEMBARQUEMENT)) {
            return;
        }
        if (depart == null || operation.getAgence() == null
                || !Objects.equals(operation.getAgence().getId(), agenceId(depart))) {
            throw new IllegalArgumentException(
                    "L'agence de l'opération doit être celle de l'emplacement source.");
        }
    }

    private boolean estSortieTransportValide(
            OperationColis operation,
            RemiseColis remise,
            Long colisId,
            Integer quantite,
            Emplacement depart,
            Utilisateur acteur) {
        if (operation == null || remise != null || depart == null
                || (operation.getTypeOperation() != TypeOperation.EMBARQUEMENT
                && operation.getTypeOperation() != TypeOperation.REEMBARQUEMENT)
                || !Objects.equals(
                operation.getColisTransport().getColis().getId(), colisId)
                || !Objects.equals(operation.getQuantiteConcernee(), quantite)
                || !Objects.equals(operation.getUtilisateur().getId(), acteur.getId())
                || !Objects.equals(
                operation.getColisTransport().getTransport().getId(),
                operation.getTransportArret().getTransport().getId())
                || operation.getAgence() == null
                || !Objects.equals(
                operation.getAgence().getId(), depart.getAgence().getId())
                || operation.getTransportArret().getOrdreReel() == null
                || operation.getTransportArret().getDateReelle() == null
                || !Objects.equals(
                operation.getTransportArret().getLieu().getId(),
                depart.getAgence().getLieu().getId())) {
            return false;
        }
        return mouvementStockRepository
                .findByOperation_IdOrderByDateMouvementAscIdAsc(operation.getId())
                .isEmpty();
    }

    @Transactional
    public boolean sortiesDisponibles(
            Long colisId, Map<Long, Integer> quantitesParEmplacement) {
        currentUtilisateurService.requireAuthenticatedUtilisateur();
        if (colisId == null || quantitesParEmplacement == null
                || quantitesParEmplacement.isEmpty()) {
            throw new IllegalArgumentException(
                    "Le colis et les emplacements de sortie sont obligatoires.");
        }
        if (quantitesParEmplacement.keySet().stream().anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("Un emplacement de sortie est obligatoire.");
        }

        Colis colis = colisRepository.findByIdForUpdate(colisId)
                .orElseThrow(() -> new EntityNotFoundException("Colis introuvable."));
        verifierUniteTerminale(colisId);
        if (colis.getQuantite() == null || colis.getQuantite() <= 0) {
            throw new IllegalStateException("La quantité stockable du colis est invalide.");
        }

        Map<Long, Integer> quantitesTriees = new TreeMap<>(quantitesParEmplacement);
        Map<Long, Emplacement> emplacements = verrouillerEmplacements(
                quantitesTriees.keySet());
        Set<Long> agencesAutorisees = new TreeSet<>();
        for (Emplacement emplacement : emplacements.values()) {
            agencesAutorisees.add(agenceId(emplacement));
        }
        for (Long agenceId : agencesAutorisees) {
            affectationService.exigerAffectationPourConsultation(
                    "AGENT_STOCK", agenceId);
        }
        for (Map.Entry<Long, Integer> sortie : quantitesTriees.entrySet()) {
            if (sortie.getValue() == null || sortie.getValue() <= 0) {
                throw new IllegalArgumentException(
                        "La quantité de chaque sortie doit être strictement positive.");
            }
            if (mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                    colisId, emplacements.get(sortie.getKey()).getId()) < sortie.getValue()) {
                return false;
            }
        }
        return true;
    }

    static Long agenceIdMouvement(MouvementStock mouvement) {
        if (mouvement == null) {
            throw new IllegalArgumentException("Le mouvement est obligatoire.");
        }
        return agenceIdMouvement(
                mouvement.getTypeMouvement(),
                mouvement.getEmplacementDepart(),
                mouvement.getEmplacementArrivee());
    }

    private static Long agenceIdMouvement(
            TypeMouvement typeMouvement, Emplacement depart, Emplacement arrivee) {
        Emplacement emplacement = switch (typeMouvement) {
            case ENTREE -> arrivee;
            case SORTIE -> depart;
            case DEPLACEMENT -> {
                Long agenceDepartId = agenceId(depart);
                Long agenceArriveeId = agenceId(arrivee);
                if (!Objects.equals(agenceDepartId, agenceArriveeId)) {
                    throw new IllegalStateException(
                            "Un déplacement doit rester dans la même agence.");
                }
                yield depart;
            }
        };
        return agenceId(emplacement);
    }

    private static Long agenceId(Emplacement emplacement) {
        if (emplacement == null || emplacement.getAgence() == null
                || emplacement.getAgence().getId() == null) {
            throw new IllegalStateException(
                    "Le mouvement doit être associé à une agence.");
        }
        return emplacement.getAgence().getId();
    }

    private boolean estViolationUnique(Throwable exception) {
        // cle_idempotence est la seule contrainte UNIQUE métier de MouvementStock.
        Set<Throwable> visites = Collections.newSetFromMap(new IdentityHashMap<>());
        ArrayDeque<Throwable> aExaminer = new ArrayDeque<>();
        aExaminer.add(exception);

        while (!aExaminer.isEmpty()) {
            Throwable courant = aExaminer.removeFirst();
            if (!visites.add(courant)) {
                continue;
            }
            if (courant instanceof SQLException sqlException) {
                if ("23505".equals(sqlException.getSQLState())
                        || ("23000".equals(sqlException.getSQLState())
                        && sqlException.getErrorCode() == 1062)) {
                    return true;
                }
                if (sqlException.getNextException() != null) {
                    aExaminer.addLast(sqlException.getNextException());
                }
            }
            if (courant.getCause() != null) {
                aExaminer.addLast(courant.getCause());
            }
        }
        return false;
    }

    private void validerCleIdempotence(String cleIdempotence) {
        if (cleIdempotence == null || cleIdempotence.isBlank()
                || cleIdempotence.length() > 100) {
            throw new IllegalArgumentException(
                    "La clé d'idempotence doit contenir entre 1 et 100 caractères.");
        }
    }

    private void validerCommande(
            TypeMouvement typeMouvement,
            Long colisId,
            Integer quantite,
            Long emplacementDepartId,
            Long emplacementArriveeId) {
        if (typeMouvement == null) {
            throw new IllegalArgumentException("Le type de mouvement est obligatoire.");
        }
        if (colisId == null) {
            throw new IllegalArgumentException("Le colis est obligatoire.");
        }
        if (quantite == null || quantite <= 0) {
            throw new IllegalArgumentException("La quantité doit être strictement positive.");
        }

        boolean formeValide = switch (typeMouvement) {
            case ENTREE -> emplacementDepartId == null && emplacementArriveeId != null;
            case SORTIE -> emplacementDepartId != null && emplacementArriveeId == null;
            case DEPLACEMENT -> emplacementDepartId != null && emplacementArriveeId != null
                    && !Objects.equals(emplacementDepartId, emplacementArriveeId);
        };
        if (!formeValide) {
            throw new IllegalArgumentException(
                    "Les emplacements ne correspondent pas au type de mouvement.");
        }
    }

    private Map<Long, Emplacement> verrouillerEmplacements(
            Long emplacementDepartId, Long emplacementArriveeId) {
        List<Long> ids = new ArrayList<>();
        if (emplacementDepartId != null) {
            ids.add(emplacementDepartId);
        }
        if (emplacementArriveeId != null) {
            ids.add(emplacementArriveeId);
        }
        ids.sort(Comparator.naturalOrder());

        Map<Long, Emplacement> emplacements = new HashMap<>();
        for (Long id : ids) {
            Emplacement emplacement = emplacementRepository.findByIdForUpdate(id)
                    .orElseThrow(() -> new EntityNotFoundException("Emplacement introuvable."));
            emplacements.put(id, emplacement);
        }
        return emplacements;
    }

    private Map<Long, Emplacement> verrouillerEmplacements(Iterable<Long> emplacementIds) {
        Map<Long, Emplacement> emplacements = new HashMap<>();
        for (Long id : emplacementIds) {
            Emplacement emplacement = emplacementRepository.findByIdForUpdate(id)
                    .orElseThrow(() -> new EntityNotFoundException("Emplacement introuvable."));
            emplacements.put(id, emplacement);
        }
        return emplacements;
    }

    private void validerEmplacements(
            TypeMouvement typeMouvement, Emplacement depart, Emplacement arrivee) {
        if (typeMouvement == TypeMouvement.ENTREE
                && arrivee.getStatut() != StatutEmplacement.ACTIF) {
            throw new IllegalArgumentException(
                    "Une entrée doit cibler un emplacement actif.");
        }
        if (typeMouvement == TypeMouvement.DEPLACEMENT) {
            if (!Objects.equals(depart.getAgence().getId(), arrivee.getAgence().getId())) {
                throw new IllegalArgumentException(
                        "Un déplacement doit rester dans la même agence.");
            }
            if (arrivee.getStatut() != StatutEmplacement.ACTIF) {
                throw new IllegalArgumentException(
                        "La destination du déplacement doit être active.");
            }
        }
    }

    private void verifierUniteTerminale(Long colisId) {
        Long nombreEnfants = entityManager.createQuery(
                        "select count(enfant) from Colis enfant where enfant.parent.id = :colisId",
                        Long.class)
                .setParameter("colisId", colisId)
                .getSingleResult();
        if (nombreEnfants > 0) {
            throw new IllegalArgumentException(
                    "Un colis ayant des sous-colis ne peut pas être stocké séparément.");
        }
    }

    private void verifierReferences(
            Long colisId, OperationColis operation, RemiseColis remise) {
        if (operation != null
                && !Objects.equals(
                        operation.getColisTransport().getColis().getId(), colisId)) {
            throw new IllegalArgumentException(
                    "L'opération Transport ne concerne pas ce colis.");
        }
        if (remise != null && !Objects.equals(remise.getColis().getId(), colisId)) {
            throw new IllegalArgumentException("La remise ne concerne pas ce colis.");
        }
    }

    private void verifierSoldesEtQuantite(
            Colis colis,
            TypeMouvement typeMouvement,
            Integer quantite,
            Emplacement depart,
            Emplacement arrivee) {
        if (colis.getQuantite() == null || colis.getQuantite() <= 0) {
            throw new IllegalStateException("La quantité stockable du colis est invalide.");
        }

        Long soldeGlobalAvant = mouvementStockRepository
                .calculerSoldeGlobalGere(colis.getId());
        long soldeGlobalApres = soldeGlobalAvant;
        long soldeDepart = depart == null ? 0
                : mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                        colis.getId(), depart.getId());
        long soldeArrivee = arrivee == null ? 0
                : mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                        colis.getId(), arrivee.getId());

        if ((typeMouvement == TypeMouvement.SORTIE
                || typeMouvement == TypeMouvement.DEPLACEMENT)
                && soldeDepart < quantite) {
            throw new IllegalArgumentException(
                    "Le solde de l'emplacement de départ est insuffisant.");
        }

        if (depart != null) {
            soldeGlobalApres += Math.max(0, soldeDepart - quantite)
                    - Math.max(0, soldeDepart);
        }
        if (arrivee != null) {
            soldeGlobalApres += Math.max(0, soldeArrivee + quantite)
                    - Math.max(0, soldeArrivee);
        }
        if (soldeGlobalApres > colis.getQuantite()
                && soldeGlobalApres > soldeGlobalAvant) {
            throw new IllegalArgumentException(
                    "Le mouvement dépasserait la quantité stockable du colis.");
        }
    }

    private MouvementStock retournerSiMemeCommande(
            MouvementStock existant,
            TypeMouvement typeMouvement,
            Long colisId,
            Integer quantite,
            Long emplacementDepartId,
            Long emplacementArriveeId,
            Long operationId,
            Long remiseId) {
        if (!MouvementStockService.correspondAuContenu(
                existant, typeMouvement, colisId, quantite,
                emplacementDepartId, emplacementArriveeId, operationId, remiseId)) {
            throw new IllegalArgumentException(
                    "La clé d'idempotence est déjà utilisée pour une autre commande.");
        }
        return existant;
    }

    private <T> T requireEntity(Class<T> type, Long id, String label) {
        T entity = entityManager.find(type, id);
        if (entity == null) {
            throw new EntityNotFoundException(label + " introuvable.");
        }
        return entity;
    }
}
