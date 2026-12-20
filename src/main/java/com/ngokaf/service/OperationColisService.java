package com.ngokaf.service;

import com.ngokaf.entity.*;
import com.ngokaf.repository.ColisRepository;
import com.ngokaf.repository.ColisTransportRepository;
import com.ngokaf.repository.EmplacementRepository;
import com.ngokaf.repository.OperationColisRepository;
import com.ngokaf.repository.TransportArretRepository;
import com.ngokaf.repository.TransportRepository;
import com.ngokaf.security.CurrentUtilisateurService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.PersistenceContext;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

@Service
public class OperationColisService {

    private static final List<TypeOperation> TYPES_EMBARQUEMENT =
            List.of(TypeOperation.EMBARQUEMENT, TypeOperation.REEMBARQUEMENT);

    @PersistenceContext
    private EntityManager entityManager;

    private final ColisRepository colisRepository;
    private final ColisTransportRepository colisTransportRepository;
    private final EmplacementRepository emplacementRepository;
    private final TransportArretRepository transportArretRepository;
    private final TransportRepository transportRepository;
    private final OperationColisRepository operationColisRepository;
    private final CurrentUtilisateurService currentUtilisateurService;
    private final MouvementStockService mouvementStockService;
    private final AffectationService affectationService;
    private final Clock clock;

    public OperationColisService(ColisRepository colisRepository,
                                 ColisTransportRepository colisTransportRepository,
                                 EmplacementRepository emplacementRepository,
                                 TransportArretRepository transportArretRepository,
                                 TransportRepository transportRepository,
                                 OperationColisRepository operationColisRepository,
                                 CurrentUtilisateurService currentUtilisateurService,
                                 MouvementStockService mouvementStockService,
                                 AffectationService affectationService,
                                 Clock clock) {
        this.colisRepository = colisRepository;
        this.colisTransportRepository = colisTransportRepository;
        this.emplacementRepository = emplacementRepository;
        this.transportArretRepository = transportArretRepository;
        this.transportRepository = transportRepository;
        this.operationColisRepository = operationColisRepository;
        this.currentUtilisateurService = currentUtilisateurService;
        this.mouvementStockService = mouvementStockService;
        this.affectationService = affectationService;
        this.clock = clock;
    }

    @Transactional
    public OperationColis embarquer(Long participationId, Long arretId,
                                    Integer quantite, String observations,
                                    String cleIdempotence, Long agenceId) {
        return embarquerInterne(participationId, arretId, quantite, null,
                agenceId, observations, cleIdempotence);
    }

    @Transactional
    public OperationColis embarquer(Long participationId, Long arretId,
                                    Integer quantite, Long emplacementStockId,
                                    String observations, String cleIdempotence) {
        return embarquerInterne(participationId, arretId, quantite, emplacementStockId,
                null, observations, cleIdempotence);
    }

    private OperationColis embarquerInterne(
            Long participationId, Long arretId, Integer quantite,
            Long emplacementStockId, Long agenceId,
            String observations, String cleIdempotence) {
        Utilisateur acteur = currentUtilisateurService.requireAuthenticatedUtilisateur();
        validerCleIdempotence(cleIdempotence);
        OperationColis rejouee = rejouerSiExistante(cleIdempotence,
                TypeOperation.EMBARQUEMENT, participationId, arretId, quantite,
                observations, false, emplacementStockId, agenceId, acteur);
        if (rejouee != null) {
            return rejouee;
        }
        ColisTransport participation = verrouillerParticipation(participationId);
        rejouee = rejouerSiExistante(cleIdempotence,
                TypeOperation.EMBARQUEMENT, participationId, arretId, quantite,
                observations, false, emplacementStockId, agenceId, acteur);
        if (rejouee != null) {
            return rejouee;
        }
        validerQuantite(quantite);
        TransportArret arret = requireArretCourant(participation, arretId, false);
        Agence agence = verifierEmplacementAuLieu(
                emplacementStockId, agenceId, arret, TypeOperation.EMBARQUEMENT);
        validerParticipationActive(participation);

        long embarquee = somme(participationId, TYPES_EMBARQUEMENT);
        long dechargee = somme(participationId, List.of(TypeOperation.DECHARGEMENT));
        if (embarquee != 0 || dechargee != 0) {
            throw new IllegalStateException(
                    "Un colis déjà embarqué doit être réembarqué après un déchargement temporaire.");
        }
        return enregistrerEmbarquement(participation, arret, acteur, quantite,
                observations, TypeOperation.EMBARQUEMENT, cleIdempotence,
                emplacementStockId, agence);
    }

    @Transactional
    public OperationColis reembarquer(Long participationId, Long arretId,
                                      Integer quantite, String observations,
                                      String cleIdempotence, Long agenceId) {
        return reembarquerInterne(participationId, arretId, quantite, null,
                agenceId, observations, cleIdempotence);
    }

    @Transactional
    public OperationColis reembarquer(Long participationId, Long arretId,
                                      Integer quantite, Long emplacementStockId,
                                      String observations, String cleIdempotence) {
        return reembarquerInterne(participationId, arretId, quantite, emplacementStockId,
                null, observations, cleIdempotence);
    }

    private OperationColis reembarquerInterne(
            Long participationId, Long arretId, Integer quantite,
            Long emplacementStockId, Long agenceId,
            String observations, String cleIdempotence) {
        Utilisateur acteur = currentUtilisateurService.requireAuthenticatedUtilisateur();
        validerCleIdempotence(cleIdempotence);
        OperationColis rejouee = rejouerSiExistante(cleIdempotence,
                TypeOperation.REEMBARQUEMENT, participationId, arretId, quantite,
                observations, false, emplacementStockId, agenceId, acteur);
        if (rejouee != null) {
            return rejouee;
        }
        ColisTransport participation = verrouillerParticipation(participationId);
        rejouee = rejouerSiExistante(cleIdempotence,
                TypeOperation.REEMBARQUEMENT, participationId, arretId, quantite,
                observations, false, emplacementStockId, agenceId, acteur);
        if (rejouee != null) {
            return rejouee;
        }
        validerQuantite(quantite);
        TransportArret arret = requireArretCourant(participation, arretId, false);
        Agence agence = verifierEmplacementAuLieu(
                emplacementStockId, agenceId, arret, TypeOperation.REEMBARQUEMENT);
        validerParticipationActive(participation);

        long embarquee = somme(participationId, TYPES_EMBARQUEMENT);
        long dechargee = somme(participationId, List.of(TypeOperation.DECHARGEMENT));
        OperationColis derniere = operationColisRepository
                .findFirstByColisTransport_IdOrderByDateOperationDescIdDesc(participationId)
                .orElseThrow(() -> new IllegalStateException(
                        "Aucun embarquement antérieur ne permet un réembarquement."));
        if (embarquee == 0 || dechargee == 0
                || derniere.getTypeOperation() != TypeOperation.DECHARGEMENT
                || derniere.isClotureParticipation()) {
            throw new IllegalStateException(
                    "Le réembarquement exige un déchargement temporaire précédent.");
        }
        return enregistrerEmbarquement(participation, arret, acteur, quantite,
                observations, TypeOperation.REEMBARQUEMENT, cleIdempotence,
                emplacementStockId, agence);
    }

    @Transactional
    public OperationColis decharger(Long participationId, Long arretId,
                                    Integer quantite, boolean definitif,
                                    String observations, String cleIdempotence,
                                    Long agenceId) {
        return dechargerInterne(participationId, arretId, quantite, definitif,
                null, agenceId, observations, cleIdempotence);
    }

    @Transactional
    public OperationColis decharger(Long participationId, Long arretId,
                                    Integer quantite, boolean definitif,
                                    Long emplacementStockId,
                                    String observations, String cleIdempotence) {
        return dechargerInterne(participationId, arretId, quantite, definitif,
                emplacementStockId, null, observations, cleIdempotence);
    }

    private OperationColis dechargerInterne(
            Long participationId, Long arretId, Integer quantite, boolean definitif,
            Long emplacementStockId, Long agenceId,
            String observations, String cleIdempotence) {
        Utilisateur acteur = currentUtilisateurService.requireAuthenticatedUtilisateur();
        validerCleIdempotence(cleIdempotence);
        OperationColis rejouee = rejouerSiExistante(cleIdempotence,
                TypeOperation.DECHARGEMENT, participationId, arretId, quantite,
                observations, definitif, emplacementStockId, agenceId, acteur);
        if (rejouee != null) {
            return rejouee;
        }
        ColisTransport participation = verrouillerParticipation(participationId);
        rejouee = rejouerSiExistante(cleIdempotence,
                TypeOperation.DECHARGEMENT, participationId, arretId, quantite,
                observations, definitif, emplacementStockId, agenceId, acteur);
        if (rejouee != null) {
            return rejouee;
        }
        validerQuantite(quantite);
        TransportArret arret = requireArretCourant(participation, arretId, true);
        Agence agence = verifierEmplacementAuLieu(
                emplacementStockId, agenceId, arret, TypeOperation.DECHARGEMENT);
        validerParticipationActive(participation);

        long embarquee = somme(participationId, TYPES_EMBARQUEMENT);
        long dechargee = somme(participationId, List.of(TypeOperation.DECHARGEMENT));
        long solde = embarquee - dechargee;
        if (solde < 0) {
            throw new IllegalStateException("Le cumul des opérations produit un solde négatif.");
        }
        if (quantite > solde) {
            throw new IllegalArgumentException("Le déchargement dépasse le solde à bord.");
        }
        if (definitif && quantite != solde) {
            throw new IllegalArgumentException(
                    "Un déchargement définitif doit ramener le solde à bord à zéro.");
        }

        LocalDateTime maintenant = LocalDateTime.now(clock);
        OperationColis operation = new OperationColis(
                TypeOperation.DECHARGEMENT,
                quantite,
                observations,
                participation,
                acteur,
                agence,
                arret,
                definitif,
                cleIdempotence,
                maintenant);
        participation.enregistrerDechargement(maintenant, definitif, arret);
        operationColisRepository.save(operation);
        enregistrerMouvementStock(operation, emplacementStockId);
        return operation;
    }

    @Transactional(readOnly = true)
    public EtatColisTransport consulterEtat(Long participationId) {
        currentUtilisateurService.requireAuthenticatedUtilisateur();
        ColisTransport participation = colisTransportRepository.findById(participationId)
                .orElseThrow(() -> new EntityNotFoundException("Participation introuvable."));
        Transport transport = participation.getTransport();
        exigerAffectationPourConsultationDansUneAgence(
                List.of(transport.getAgenceDepart().getId(),
                        transport.getAgenceFinale().getId()));
        long embarquee = somme(participationId, TYPES_EMBARQUEMENT);
        long dechargee = somme(participationId, List.of(TypeOperation.DECHARGEMENT));
        long solde = embarquee - dechargee;
        if (solde < 0) {
            throw new IllegalStateException("Le cumul des opérations produit un solde négatif.");
        }
        return new EtatColisTransport(embarquee, dechargee, solde, participation.isTerminee());
    }

    private OperationColis enregistrerEmbarquement(
            ColisTransport participation, TransportArret arret, Utilisateur acteur,
            int quantite, String observations, TypeOperation type,
            String cleIdempotence, Long emplacementStockId, Agence agence) {
        long embarquee = somme(participation.getId(), TYPES_EMBARQUEMENT);
        long dechargee = somme(participation.getId(), List.of(TypeOperation.DECHARGEMENT));
        long solde = embarquee - dechargee;
        if (solde < 0 || solde + quantite > participation.getQuantitePrevue()) {
            throw new IllegalArgumentException(
                    "L'embarquement dépasserait la quantité maximale prévue à bord.");
        }
        LocalDateTime maintenant = LocalDateTime.now(clock);
        OperationColis operation = new OperationColis(
                type, quantite, observations, participation, acteur, agence, arret, false,
                cleIdempotence,
                maintenant);
        participation.enregistrerEmbarquement(maintenant);
        operationColisRepository.save(operation);
        enregistrerMouvementStock(operation, emplacementStockId);
        return operation;
    }

    private ColisTransport verrouillerParticipation(Long participationId) {
        ColisTransport reference = colisTransportRepository.findById(participationId)
                .orElseThrow(() -> new EntityNotFoundException("Participation introuvable."));
        colisRepository.findByIdForUpdate(reference.getColis().getId())
                .orElseThrow(() -> new EntityNotFoundException("Colis introuvable."));
        return colisTransportRepository.findByIdForUpdate(participationId)
                .orElseThrow(() -> new EntityNotFoundException("Participation introuvable."));
    }

    private TransportArret requireArretCourant(
            ColisTransport participation, Long arretId, boolean dechargement) {
        Transport transport = transportRepository.findByIdForUpdate(
                        participation.getTransport().getId())
                .orElseThrow(() -> new EntityNotFoundException("Transport introuvable."));
        TransportArret arret = transportArretRepository.findByIdForUpdate(arretId)
                .orElseThrow(() -> new EntityNotFoundException("Arrêt de transport introuvable."));
        if (!arret.getTransport().getId().equals(participation.getTransport().getId())) {
            throw new IllegalArgumentException(
                    "L'arrêt n'appartient pas au transport de la participation.");
        }
        if (arret.getOrdreReel() == null || arret.getDateReelle() == null) {
            throw new IllegalStateException(
                    "Une opération de colis exige un arrêt dont le passage réel est enregistré.");
        }
        Integer ordreCourant = transportArretRepository.maxOrdreReel(transport.getId());
        if (!Objects.equals(ordreCourant, arret.getOrdreReel())) {
            throw new IllegalStateException(
                    "Une opération ne peut pas être enregistrée sur un arrêt déjà dépassé.");
        }
        if (transport.getDateArriveeReelle() != null
                && (!dechargement || arret.getTypeArret() != TypeArret.ARRIVEE)) {
            throw new IllegalStateException(
                    "Seul un déchargement est permis à l'arrivée du transport.");
        }
        if (arret.getTypeArret() == TypeArret.ARRIVEE
                && transport.getDateArriveeReelle() == null) {
            throw new IllegalStateException(
                    "L'arrivée du transport doit être enregistrée avant les opérations à destination.");
        }
        return arret;
    }

    private OperationColis rejouerSiExistante(
            String cleIdempotence, TypeOperation type, Long participationId,
            Long arretId, Integer quantite, String observations,
            boolean clotureParticipation, Long emplacementStockId, Long agenceId,
            Utilisateur acteur) {
        OperationColis existante = operationColisRepository
                .findByCleIdempotence(cleIdempotence)
                .orElse(null);
        if (existante == null) {
            return null;
        }

        if (existante.getAgence() == null) {
            throw new AccessDeniedException(
                    "Une ancienne opération sans agence ne peut pas être rejouée.");
        }
        Agence agenceDemandee = resoudreAgenceDemandee(emplacementStockId, agenceId);
        verifierAgenceCorrespondAuLieu(
                existante.getAgence(), existante.getTransportArret());
        if (!Objects.equals(existante.getAgence().getId(), agenceDemandee.getId())) {
            throw new IllegalArgumentException(
                    "La clé d'idempotence est déjà utilisée pour une autre agence.");
        }
        affectationService.exigerAffectationPourConsultation(
                "AGENT_STOCK", existante.getAgence().getId());

        Optional<MouvementStock> mouvementAssocie = mouvementStockService
                .rechercherParCleIdempotence(cleIdempotenceMouvement(existante));

        boolean memeCommande = existante.getTypeOperation() == type
                && Objects.equals(existante.getColisTransport().getId(), participationId)
                && Objects.equals(existante.getTransportArret().getId(), arretId)
                && Objects.equals(existante.getAgence().getId(), agenceDemandee.getId())
                && Objects.equals(existante.getQuantiteConcernee(), quantite)
                && Objects.equals(existante.getObservations(), observations)
                && existante.isClotureParticipation() == clotureParticipation
                && Objects.equals(existante.getUtilisateur().getId(), acteur.getId());
        if (!memeCommande) {
            throw new IllegalArgumentException(
                    "La clé d'idempotence est déjà utilisée pour une commande différente.");
        }
        verifierMouvementStockAssocie(existante, emplacementStockId, mouvementAssocie);
        return existante;
    }

    private Agence verifierEmplacementAuLieu(
            Long emplacementStockId, Long agenceId,
            TransportArret arret, TypeOperation typeOperation) {
        Agence agence = resoudreAgenceDemandee(emplacementStockId, agenceId);
        verifierAgenceCorrespondAuLieu(agence, arret);
        if (typeOperation == TypeOperation.DECHARGEMENT || emplacementStockId == null) {
            affectationService.exigerAffectationOperationnelle(
                    "AGENT_STOCK", agence.getId());
        } else {
            affectationService.exigerAffectationPourConsultation(
                    "AGENT_STOCK", agence.getId());
        }
        return agence;
    }

    private Agence resoudreAgenceDemandee(Long emplacementStockId, Long agenceId) {
        if (emplacementStockId != null) {
            if (agenceId != null) {
                throw new IllegalArgumentException(
                        "L'agence doit être déterminée par l'emplacement fourni.");
            }
            Emplacement emplacement = emplacementRepository.findById(emplacementStockId)
                    .orElseThrow(() -> new EntityNotFoundException(
                            "Emplacement introuvable."));
            if (emplacement.getAgence() == null
                    || emplacement.getAgence().getId() == null) {
                throw new IllegalStateException(
                        "L'emplacement ne possède pas d'agence valide.");
            }
            return emplacement.getAgence();
        }
        if (agenceId == null) {
            throw new IllegalArgumentException(
                    "L'agence est obligatoire lorsqu'aucun emplacement n'est fourni.");
        }
        Agence agence = entityManager.find(Agence.class, agenceId);
        if (agence == null) {
            throw new EntityNotFoundException("Agence introuvable.");
        }
        return agence;
    }

    private void verifierAgenceCorrespondAuLieu(Agence agence, TransportArret arret) {
        if (agence == null || agence.getLieu() == null || agence.getLieu().getId() == null
                || arret == null || arret.getLieu() == null
                || arret.getLieu().getId() == null
                || !Objects.equals(agence.getLieu().getId(), arret.getLieu().getId())) {
            throw new IllegalArgumentException(
                    "L'agence ne correspond pas au lieu de l'arrêt réel.");
        }
    }

    private void exigerAffectationPourConsultationDansUneAgence(List<Long> agencesId) {
        AccessDeniedException dernierRefus = null;
        for (Long agenceId : agencesId) {
            if (agenceId == null) {
                continue;
            }
            try {
                affectationService.exigerAffectationPourConsultation(
                        "AGENT_STOCK", agenceId);
                return;
            } catch (AccessDeniedException refus) {
                dernierRefus = refus;
            }
        }
        if (dernierRefus != null) {
            throw dernierRefus;
        }
        throw new AccessDeniedException(
                "Aucune agence du transport n'autorise cette consultation.");
    }

    private void enregistrerMouvementStock(
            OperationColis operation, Long emplacementStockId) {
        if (emplacementStockId == null) {
            return;
        }
        boolean entree = operation.getTypeOperation() == TypeOperation.DECHARGEMENT;
        mouvementStockService.creer(
                entree ? TypeMouvement.ENTREE : TypeMouvement.SORTIE,
                operation.getColisTransport().getColis().getId(),
                operation.getQuantiteConcernee(),
                entree ? null : emplacementStockId,
                entree ? emplacementStockId : null,
                operation.getId(),
                null,
                cleIdempotenceMouvement(operation));
    }

    private void verifierMouvementStockAssocie(
            OperationColis operation, Long emplacementStockId,
            Optional<MouvementStock> mouvement) {
        if (emplacementStockId == null) {
            if (mouvement.isPresent()) {
                throw new IllegalArgumentException(
                        "La clé d'idempotence est déjà liée à une opération avec Stock.");
            }
            return;
        }

        boolean entree = operation.getTypeOperation() == TypeOperation.DECHARGEMENT;
        Long departId = entree ? null : emplacementStockId;
        Long arriveeId = entree ? emplacementStockId : null;
        if (mouvement.isEmpty()
                || !MouvementStockService.correspondAuContenu(
                mouvement.get(), entree ? TypeMouvement.ENTREE : TypeMouvement.SORTIE,
                operation.getColisTransport().getColis().getId(),
                operation.getQuantiteConcernee(), departId, arriveeId,
                operation.getId(), null)) {
            throw new IllegalArgumentException(
                    "La clé d'idempotence est déjà utilisée pour une commande Stock différente.");
        }
    }

    private String cleIdempotenceMouvement(OperationColis operation) {
        return "OPERATION_COLIS_" + operation.getId();
    }

    private void validerCleIdempotence(String cleIdempotence) {
        if (cleIdempotence == null || cleIdempotence.isBlank()
                || cleIdempotence.length() > 100) {
            throw new IllegalArgumentException(
                    "La clé d'idempotence doit contenir entre 1 et 100 caractères.");
        }
    }

    private void validerParticipationActive(ColisTransport participation) {
        if (participation.isTerminee()) {
            throw new IllegalStateException("Une participation terminée ne peut pas être rouverte.");
        }
        if (colisTransportRepository.existsByColis_IdAndTermineeFalseAndIdNot(
                participation.getColis().getId(), participation.getId())) {
            throw new IllegalStateException(
                    "Le colis possède une autre participation active à un transport.");
        }
    }

    private void validerQuantite(Integer quantite) {
        if (quantite == null || quantite <= 0) {
            throw new IllegalArgumentException("La quantité de l'opération doit être positive.");
        }
    }

    private long somme(Long participationId, List<TypeOperation> types) {
        Long somme = operationColisRepository.sommeQuantites(participationId, types);
        return somme == null ? 0 : somme;
    }
}
