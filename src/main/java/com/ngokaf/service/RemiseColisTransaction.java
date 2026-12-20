package com.ngokaf.service;

import com.ngokaf.entity.Colis;
import com.ngokaf.entity.Emplacement;
import com.ngokaf.entity.MouvementStock;
import com.ngokaf.entity.OperationColis;
import com.ngokaf.entity.RemiseColis;
import com.ngokaf.entity.ResultatTentativeRemise;
import com.ngokaf.entity.TentativeRemise;
import com.ngokaf.entity.TypeMouvement;
import com.ngokaf.entity.TypeOperation;
import com.ngokaf.entity.Utilisateur;
import com.ngokaf.repository.ColisRepository;
import com.ngokaf.repository.MouvementStockRepository;
import com.ngokaf.repository.RemiseColisRepository;
import com.ngokaf.repository.TentativeRemiseRepository;
import com.ngokaf.security.CodeRetraitHmac;
import com.ngokaf.security.CurrentUtilisateurService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.PersistenceContext;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

@Service
public class RemiseColisTransaction {

    @PersistenceContext
    private EntityManager entityManager;

    private final ColisRepository colisRepository;
    private final RemiseColisRepository remiseColisRepository;
    private final TentativeRemiseRepository tentativeRemiseRepository;
    private final MouvementStockRepository mouvementStockRepository;
    private final MouvementStockService mouvementStockService;
    private final CurrentUtilisateurService currentUtilisateurService;
    private final CodeRetraitHmac codeRetraitHmac;
    private final AffectationService affectationService;
    private final Clock clock;

    public RemiseColisTransaction(
            ColisRepository colisRepository,
            RemiseColisRepository remiseColisRepository,
            TentativeRemiseRepository tentativeRemiseRepository,
            MouvementStockRepository mouvementStockRepository,
            MouvementStockService mouvementStockService,
            CurrentUtilisateurService currentUtilisateurService,
            CodeRetraitHmac codeRetraitHmac,
            AffectationService affectationService,
            Clock clock) {
        this.colisRepository = colisRepository;
        this.remiseColisRepository = remiseColisRepository;
        this.tentativeRemiseRepository = tentativeRemiseRepository;
        this.mouvementStockRepository = mouvementStockRepository;
        this.mouvementStockService = mouvementStockService;
        this.currentUtilisateurService = currentUtilisateurService;
        this.codeRetraitHmac = codeRetraitHmac;
        this.affectationService = affectationService;
        this.clock = clock;
    }

    @Transactional
    public ResultatRemise remettre(CreerRemiseRequest demande, String codeRetrait) {
        validerDemande(demande);
        Map<Long, Integer> allocations = normaliserAllocations(demande);

        Colis colis = colisRepository.findByIdForUpdate(demande.colisId())
                .orElseThrow(() -> new EntityNotFoundException("Colis introuvable."));
        Utilisateur acteur = currentUtilisateurService.requireAuthenticatedUtilisateur();
        exigerAutorisationOperationnelle(colis, allocations);

        RemiseColis existante = remiseColisRepository
                .findByCleIdempotence(demande.cleIdempotence())
                .orElse(null);
        if (existante != null) {
            if (!correspondAuPayload(existante, demande, acteur.getId(),
                    mouvementStockRepository.findByRemise_IdOrderByDateMouvementAscIdAsc(
                            existante.getId()))) {
                throw new IllegalArgumentException(
                        "La clé d'idempotence est déjà utilisée pour une autre remise.");
            }
            return ResultatRemise.reussite(existante);
        }

        if (!codeRetraitHmac.verifier(
                codeRetrait, colis.getVerificateurCodeRetrait())) {
            return enregistrerTentative(
                    demande, colis, acteur, ResultatTentativeRemise.CODE_SECRET_INCORRECT, null);
        }

        if (colis.getQuantite() == null || colis.getQuantite() <= 0) {
            throw new IllegalStateException("La quantité autorisée du colis est invalide.");
        }
        if (aDesEnfants(colis.getId())) {
            return enregistrerTentative(
                    demande, colis, acteur, ResultatTentativeRemise.AUTRE,
                    "Un colis ayant des sous-colis ne peut pas être remis comme unité.");
        }

        long quantiteDejaRemise = remiseColisRepository
                .findByColisIdForUpdate(colis.getId())
                .stream()
                .mapToLong(remise -> remise.getQuantiteRemise())
                .sum();
        if (quantiteDejaRemise + demande.quantite() > colis.getQuantite()) {
            return enregistrerTentative(
                    demande, colis, acteur,
                    ResultatTentativeRemise.QUANTITE_INDISPONIBLE, null);
        }

        if (!allocations.isEmpty()
                && !mouvementStockService.sortiesDisponibles(colis.getId(), allocations)) {
            return enregistrerTentative(
                    demande, colis, acteur,
                    ResultatTentativeRemise.QUANTITE_INDISPONIBLE, null);
        }

        Emplacement emplacement = allocations.size() == 1
                ? entityManager.getReference(
                        Emplacement.class, allocations.keySet().iterator().next())
                : null;
        RemiseColis remise = new RemiseColis(
                LocalDateTime.now(clock),
                demande.quantite(),
                demande.nomReceptionnaire(),
                demande.telephoneReceptionnaire(),
                demande.observations(),
                acteur,
                colis,
                emplacement,
                demande.cleIdempotence());
        try {
            remiseColisRepository.save(remise);
            entityManager.flush();
        } catch (RuntimeException exception) {
            if (estConflitCleIdempotence(exception)) {
                throw new ConflitIdempotenceRemiseException(exception, acteur.getId());
            }
            throw exception;
        }

        for (Map.Entry<Long, Integer> allocation : allocations.entrySet()) {
            mouvementStockService.creer(
                    TypeMouvement.SORTIE,
                    colis.getId(),
                    allocation.getValue(),
                    allocation.getKey(),
                    null,
                    null,
                    remise.getId(),
                    cleIdempotenceMouvement(remise, allocation.getKey()));
        }
        return ResultatRemise.reussite(remise);
    }

    @Transactional(readOnly = true)
    public void exigerAutorisationPourRejeu(
            CreerRemiseRequest demande, Long utilisateurId) {
        validerDemande(demande);
        Map<Long, Integer> allocations = normaliserAllocations(demande);
        Utilisateur acteur = currentUtilisateurService.requireAuthenticatedUtilisateur();
        if (!Objects.equals(acteur.getId(), utilisateurId)) {
            throw new AccessDeniedException("L'utilisateur ne peut pas rejouer cette remise.");
        }
        Colis colis = colisRepository.findById(demande.colisId())
                .orElseThrow(() -> new EntityNotFoundException("Colis introuvable."));
        exigerAutorisationOperationnelle(colis, allocations);
    }

    @Transactional(readOnly = true)
    public boolean correspondAuPayload(
            RemiseColis remise,
            CreerRemiseRequest demande,
            Long utilisateurId,
            List<MouvementStock> mouvements) {
        return correspondAuPayloadInterne(remise, demande, utilisateurId, mouvements);
    }

    private boolean correspondAuPayloadInterne(
            RemiseColis remise,
            CreerRemiseRequest demande,
            Long utilisateurId,
            List<MouvementStock> mouvements) {
        Map<Long, Integer> allocations;
        try {
            allocations = normaliserAllocations(demande);
        } catch (IllegalArgumentException exception) {
            return false;
        }
        if (remise.getColis().getId() == null
                || !Objects.equals(remise.getColis().getId(), demande.colisId())
                || !Objects.equals(remise.getUtilisateur().getId(), utilisateurId)
                || !Objects.equals(remise.getQuantiteRemise(), demande.quantite())
                || !Objects.equals(
                        remise.getNomReceptionnaire(), demande.nomReceptionnaire())
                || !Objects.equals(
                        remise.getTelephoneReceptionnaire(), demande.telephoneReceptionnaire())
                || !Objects.equals(remise.getObservations(), demande.observations())) {
            return false;
        }

        Map<Long, Integer> mouvementsParEmplacement = new TreeMap<>();
        for (MouvementStock mouvement : mouvements) {
            if (mouvement.getTypeMouvement() != TypeMouvement.SORTIE
                    || !Objects.equals(mouvement.getColis().getId(), demande.colisId())
                    || !Objects.equals(mouvement.getRemise().getId(), remise.getId())
                    || mouvement.getEmplacementDepart() == null
                    || mouvement.getEmplacementArrivee() != null
                    || mouvementsParEmplacement.put(
                    mouvement.getEmplacementDepart().getId(), mouvement.getQuantite()) != null) {
                return false;
            }
        }
        Long emplacementId = remise.getEmplacement() == null
                ? null : remise.getEmplacement().getId();
        Long emplacementAttendu = allocations.size() == 1
                ? allocations.keySet().iterator().next() : null;
        return Objects.equals(emplacementId, emplacementAttendu)
                && mouvementsParEmplacement.equals(allocations);
    }

    private ResultatRemise enregistrerTentative(
            CreerRemiseRequest demande,
            Colis colis,
            Utilisateur acteur,
            ResultatTentativeRemise resultat,
            String motifEchec) {
        TentativeRemise tentative = new TentativeRemise(
                LocalDateTime.now(clock),
                demande.quantite(),
                resultat,
                motifEchec,
                demande.nomReceptionnaire(),
                demande.telephoneReceptionnaire(),
                colis,
                acteur,
                null);
        tentativeRemiseRepository.save(tentative);
        return ResultatRemise.echec(tentative);
    }

    private void validerDemande(CreerRemiseRequest demande) {
        if (demande == null || demande.colisId() == null) {
            throw new IllegalArgumentException("Le colis est obligatoire.");
        }
        if (demande.quantite() == null || demande.quantite() <= 0) {
            throw new IllegalArgumentException("La quantité remise doit être positive.");
        }
        if (demande.nomReceptionnaire() == null
                || demande.nomReceptionnaire().isBlank()
                || demande.nomReceptionnaire().length() > 100) {
            throw new IllegalArgumentException("Le nom du réceptionnaire est invalide.");
        }
        if (demande.telephoneReceptionnaire() == null
                || demande.telephoneReceptionnaire().isBlank()
                || demande.telephoneReceptionnaire().length() > 20) {
            throw new IllegalArgumentException(
                    "Le téléphone du réceptionnaire est invalide.");
        }
        if (demande.cleIdempotence() == null
                || demande.cleIdempotence().isBlank()
                || demande.cleIdempotence().length() > 100) {
            throw new IllegalArgumentException(
                    "La clé d'idempotence doit contenir entre 1 et 100 caractères.");
        }
    }

    private Map<Long, Integer> normaliserAllocations(CreerRemiseRequest demande) {
        List<AllocationRemiseStock> sources = demande.allocationsStock();
        if (sources == null || sources.isEmpty()) {
            return Map.of();
        }
        Map<Long, Integer> allocations = new TreeMap<>();
        long total = 0;
        for (AllocationRemiseStock source : sources) {
            if (source == null || source.emplacementId() == null
                    || source.quantite() == null || source.quantite() <= 0) {
                throw new IllegalArgumentException(
                        "Chaque allocation Stock exige un emplacement et une quantité positive.");
            }
            if (allocations.put(source.emplacementId(), source.quantite()) != null) {
                throw new IllegalArgumentException(
                        "Un emplacement ne peut apparaître qu'une fois par remise.");
            }
            total += source.quantite();
        }
        if (total != demande.quantite()) {
            throw new IllegalArgumentException(
                    "La somme des sorties Stock doit correspondre à la quantité remise.");
        }
        return allocations;
    }

    private boolean aDesEnfants(Long colisId) {
        return entityManager.createQuery(
                        "select count(enfant) from Colis enfant where enfant.parent.id = :colisId",
                        Long.class)
                .setParameter("colisId", colisId)
                .getSingleResult() > 0;
    }

    private void exigerAutorisationOperationnelle(
            Colis colis, Map<Long, Integer> allocations) {
        Long agenceId = determinerAgenceAutorisation(colis, allocations);
        affectationService.exigerAffectationOperationnelle("AGENT_STOCK", agenceId);
    }

    private Long determinerAgenceAutorisation(
            Colis colis, Map<Long, Integer> allocations) {
        List<MouvementStock> mouvementsStock =
                mouvementStockRepository.findByColis_IdOrderByDateMouvementAscIdAsc(
                        colis.getId());
        if (!mouvementsStock.isEmpty()) {
            if (allocations.isEmpty()) {
                throw new AccessDeniedException(
                        "Les allocations Stock sont obligatoires pour localiser le colis.");
            }
            return determinerAgenceAllocations(allocations);
        }

        Long participationsTransport = entityManager.createQuery(
                        "select count(ct) from ColisTransport ct "
                                + "where ct.colis.id = :colisId",
                        Long.class)
                .setParameter("colisId", colis.getId())
                .getSingleResult();
        OperationColis derniereOperationTransport = null;
        if (participationsTransport > 0) {
            List<OperationColis> operations =
                    entityManager.createQuery(
                                    "select o from OperationColis o "
                                            + "where o.colisTransport.colis.id = :colisId "
                                            + "order by o.dateOperation desc, o.id desc",
                                    OperationColis.class)
                            .setParameter("colisId", colis.getId())
                            .setMaxResults(1)
                            .getResultList();
            if (!operations.isEmpty()) {
                derniereOperationTransport = operations.get(0);
            }
        }

        if (!allocations.isEmpty()) {
            Long agenceAllocationsId = determinerAgenceAllocations(allocations);
            if (participationsTransport > 0) {
                if (derniereOperationTransport == null
                        || derniereOperationTransport.getTypeOperation()
                        != TypeOperation.DECHARGEMENT) {
                    throw new AccessDeniedException(
                            "L'agence du dernier déchargement ne peut pas être déterminée.");
                }
                Long agenceDechargementId =
                        determinerAgenceOperation(derniereOperationTransport);
                if (!Objects.equals(agenceAllocationsId, agenceDechargementId)) {
                    throw new AccessDeniedException(
                            "Les emplacements ne correspondent pas à l'agence du déchargement.");
                }
                return agenceDechargementId;
            }
            if (participationsTransport == 0
                    && !Objects.equals(agenceAllocationsId, agenceOrigineId(colis))) {
                throw new AccessDeniedException(
                        "L'agence des emplacements ne correspond pas à l'agence d'origine.");
            }
            return agenceAllocationsId;
        }

        if (participationsTransport > 0) {
            if (derniereOperationTransport == null
                    || derniereOperationTransport.getTypeOperation()
                    != TypeOperation.DECHARGEMENT) {
                throw new AccessDeniedException(
                        "L'agence du dernier déchargement ne peut pas être déterminée.");
            }
            return determinerAgenceOperation(derniereOperationTransport);
        }

        return agenceOrigineId(colis);
    }

    private Long determinerAgenceAllocations(Map<Long, Integer> allocations) {
        Set<Long> agences = new TreeSet<>();
        for (Long emplacementId : allocations.keySet()) {
            Emplacement emplacement = entityManager.find(Emplacement.class, emplacementId);
            if (emplacement == null || emplacement.getAgence() == null
                    || emplacement.getAgence().getId() == null) {
                throw new AccessDeniedException(
                        "L'agence de remise ne peut pas être déterminée.");
            }
            agences.add(emplacement.getAgence().getId());
        }
        if (agences.size() != 1) {
            throw new AccessDeniedException(
                    "Une remise ne peut pas utiliser plusieurs agences.");
        }
        return agences.iterator().next();
    }

    private Long determinerAgenceOperation(OperationColis operation) {
        Long agenceId = operation.getAgence() == null
                ? null : operation.getAgence().getId();
        if (agenceId == null) {
            throw new AccessDeniedException(
                    "L'agence du dernier déchargement ne peut pas être déterminée.");
        }
        return agenceId;
    }

    private Long agenceOrigineId(Colis colis) {
        Long agenceOrigineId = colis.getExpedition() == null
                || colis.getExpedition().getAgenceOrigine() == null
                ? null : colis.getExpedition().getAgenceOrigine().getId();
        if (agenceOrigineId == null) {
            throw new AccessDeniedException(
                    "L'agence autorisant la remise ne peut pas être déterminée.");
        }
        return agenceOrigineId;
    }

    private String cleIdempotenceMouvement(RemiseColis remise, Long emplacementId) {
        return "REMISE_" + remise.getId() + "_SOURCE_" + emplacementId;
    }

    private boolean estConflitCleIdempotence(Throwable exception) {
        Set<Throwable> visites = Collections.newSetFromMap(new IdentityHashMap<>());
        ArrayDeque<Throwable> aExaminer = new ArrayDeque<>();
        aExaminer.add(exception);
        while (!aExaminer.isEmpty()) {
            Throwable courant = aExaminer.removeFirst();
            if (!visites.add(courant)) {
                continue;
            }
            if (courant instanceof SQLException sqlException) {
                String message = sqlException.getMessage();
                boolean violationUnique = "23505".equals(sqlException.getSQLState())
                        || ("23000".equals(sqlException.getSQLState())
                        && sqlException.getErrorCode() == 1062);
                if (violationUnique && message != null
                        && message.toLowerCase().contains(
                        "uk_remise_colis_cle_idempotence")) {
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
}
