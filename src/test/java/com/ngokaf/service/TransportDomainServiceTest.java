package com.ngokaf.service;

import com.ngokaf.entity.*;
import com.ngokaf.repository.JournalAuditRepository;
import com.ngokaf.repository.MouvementStockRepository;
import com.ngokaf.repository.RoleRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.PersistenceContext;
import jakarta.validation.Validator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class TransportDomainServiceTest {

    @PersistenceContext
    private EntityManager entityManager;

    @Autowired
    private TransportService transportService;

    @Autowired
    private ColisTransportService colisTransportService;

    @Autowired
    private OperationColisService operationColisService;

    @Autowired
    private EmplacementService emplacementService;

    @Autowired
    private MouvementStockService mouvementStockService;

    @Autowired
    private MouvementStockRepository mouvementStockRepository;

    @Autowired
    private RoleRepository roleRepository;

    @Autowired
    private Validator validator;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @SpyBean
    private JournalAuditRepository journalAuditRepository;

    @SpyBean
    private MouvementStockService mouvementStockServiceSpy;

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
        reset(journalAuditRepository, mouvementStockServiceSpy);
    }

    @Test
    void creeLeTransportEtCopieLesArretsSansInventerLaDateIntermediaire() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());

        Transport transport = transportService.creerTransport(fixture.demandeTransport());

        assertThat(transport.getStatut()).isEqualTo("PLANIFIE");
        assertThat(transport.getDateDepartReelle()).isNull();
        assertThat(transport.getDateArriveeReelle()).isNull();
        assertThat(transport.getArrets()).hasSize(3);
        assertThat(transport.getArrets())
                .extracting(TransportArret::getOrdrePrevu)
                .containsExactly(1, 2, 3);

        TransportArret depart = transport.getArrets().get(0);
        TransportArret intermediaire = transport.getArrets().get(1);
        TransportArret arrivee = transport.getArrets().get(2);
        assertThat(depart.getTypeArret()).isEqualTo(TypeArret.DEPART);
        assertThat(depart.getDatePrevue()).isEqualTo(fixture.departPrevu);
        assertThat(intermediaire.getTypeArret()).isEqualTo(TypeArret.INTERMEDIAIRE);
        assertThat(intermediaire.getDatePrevue()).isNull();
        assertThat(intermediaire.getHeureIndicative()).isEqualTo(LocalTime.of(9, 30));
        assertThat(intermediaire.getObservations()).isEqualTo("Observation planifiée");
        assertThat(arrivee.getTypeArret()).isEqualTo(TypeArret.ARRIVEE);
        assertThat(arrivee.getDatePrevue()).isEqualTo(fixture.arriveePrevue);
        assertThat(Itineraire.class.getDeclaredFields())
                .noneMatch(field -> field.getName().startsWith("agence"));
    }

    @Test
    void ignoreLeStatutFourniEtInitialiseToujoursLeTransportCommePlanifie() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());

        Transport transport = transportService.creerTransport(
                fixture.demandeTransport("TR-" + UUID.randomUUID(), "TERMINE"));

        assertThat(transport.getStatut()).isEqualTo("PLANIFIE");
    }

    @Test
    void refuseLaCreationQuandLagenceFinaleEstInactiveSansCreerDeTransport() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());
        fixture.agenceFinale.setStatut("INACTIVE");
        entityManager.flush();
        Long transportsAvant = entityManager.createQuery(
                "select count(t) from Transport t", Long.class).getSingleResult();

        assertThatThrownBy(() -> transportService.creerTransport(fixture.demandeTransport()))
                .isInstanceOf(AccessDeniedException.class);

        assertThat(entityManager.createQuery(
                "select count(t) from Transport t", Long.class).getSingleResult())
                .isEqualTo(transportsAvant);
    }

    @Test
    void refuseLaCreationQuandLagenceFinaleEstInexistanteSansCreerDeTransport() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());
        Long agenceFinaleInexistanteId = entityManager.createQuery(
                "select max(a.id) from Agence a", Long.class).getSingleResult() + 1;
        CreerTransportRequest demande = new CreerTransportRequest(
                "TR-" + UUID.randomUUID(),
                fixture.departPrevu,
                fixture.arriveePrevue,
                "PLANIFIE",
                null,
                fixture.bus.getId(),
                fixture.itineraire.getId(),
                fixture.agenceDepart.getId(),
                agenceFinaleInexistanteId);
        Long transportsAvant = entityManager.createQuery(
                "select count(t) from Transport t", Long.class).getSingleResult();

        assertThatThrownBy(() -> transportService.creerTransport(demande))
                .isInstanceOf(EntityNotFoundException.class)
                .hasMessage("Agence d'arrivée introuvable.");

        assertThat(entityManager.createQuery(
                "select count(t) from Transport t", Long.class).getSingleResult())
                .isEqualTo(transportsAvant);
    }

    @Test
    void ajouteEtAuditeUnArretHorsItineraireAuProchainOrdreReel() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());
        Transport transport = transportService.creerTransport(fixture.demandeTransport());
        TransportArret depart = transport.getArrets().get(0);

        transportService.enregistrerPassageArret(depart.getId());
        TransportArret arretHorsPlan = transportService.ajouterArretHorsItineraire(
                transport.getId(), fixture.lieuHorsPlan.getId(), UUID.randomUUID().toString());

        assertThat(arretHorsPlan.isEstPrevu()).isFalse();
        assertThat(arretHorsPlan.getOrdrePrevu()).isNull();
        assertThat(arretHorsPlan.getDatePrevue()).isNull();
        assertThat(arretHorsPlan.getTypeArret()).isEqualTo(TypeArret.INTERMEDIAIRE);
        assertThat(arretHorsPlan.getOrdreReel()).isEqualTo(2);
        assertThat(arretHorsPlan.getDateReelle()).isNotNull();
        assertThat(entityManager.createQuery(
                "select count(j) from JournalAudit j "
                        + "where j.entiteCible = 'TransportArret' "
                        + "and j.identifiantCible = :id", Long.class)
                .setParameter("id", arretHorsPlan.getId())
                .getSingleResult()).isEqualTo(1L);
    }

    @Test
    void rejoueUnAjoutArretSansCreerUnSecondArretNiAuditEtRefuseUnContenuDifferent() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());
        Transport transport = transportService.creerTransport(fixture.demandeTransport());
        transportService.enregistrerPassageArret(transport.getArrets().get(0).getId());
        String cle = UUID.randomUUID().toString();

        TransportArret premier = transportService.ajouterArretHorsItineraire(
                transport.getId(), fixture.lieuHorsPlan.getId(), cle);
        TransportArret rejoue = transportService.ajouterArretHorsItineraire(
                transport.getId(), fixture.lieuHorsPlan.getId(), cle);

        assertThat(rejoue.getId()).isEqualTo(premier.getId());
        assertThat(entityManager.createQuery(
                "select count(a) from TransportArret a "
                        + "where a.transport.id = :transportId and a.estPrevu = false",
                Long.class)
                .setParameter("transportId", transport.getId())
                .getSingleResult()).isEqualTo(1L);
        assertThat(entityManager.createQuery(
                "select count(j) from JournalAudit j "
                        + "where j.entiteCible = 'TransportArret' "
                        + "and j.identifiantCible = :id", Long.class)
                .setParameter("id", premier.getId())
                .getSingleResult()).isEqualTo(1L);
        assertThatThrownBy(() -> transportService.ajouterArretHorsItineraire(
                transport.getId(), fixture.agenceDepart.getLieu().getId(), cle))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void refuseUnArretHorsItineraireSansAuthentification() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());
        Transport transport = transportService.creerTransport(fixture.demandeTransport());
        transportService.enregistrerPassageArret(transport.getArrets().get(0).getId());
        SecurityContextHolder.clearContext();

        assertThatThrownBy(() -> transportService.ajouterArretHorsItineraire(
                transport.getId(), fixture.lieuHorsPlan.getId(), UUID.randomUUID().toString()))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void refuseLesOperationsTransportSansAffectationAgentEnregistrement() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());
        Transport transport = transportService.creerTransport(fixture.demandeTransport());
        TransportArret depart = transport.getArrets().get(0);
        Long nombreTransportsAvant = entityManager.createQuery(
                "select count(t) from Transport t", Long.class).getSingleResult();

        Utilisateur agentStock = creerUtilisateurAvecRole(
                "AGENT_STOCK", fixture.agenceDepart);
        authentifier(agentStock.getEmail());

        assertThatThrownBy(() -> transportService.creerTransport(fixture.demandeTransport()))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> transportService.enregistrerPassageArret(depart.getId()))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> transportService.ajouterArretHorsItineraire(
                transport.getId(), fixture.lieuHorsPlan.getId(), UUID.randomUUID().toString()))
                .isInstanceOf(AccessDeniedException.class);

        assertThat(entityManager.createQuery(
                "select count(t) from Transport t", Long.class).getSingleResult())
                .isEqualTo(nombreTransportsAvant);
        assertThat(depart.getDateReelle()).isNull();
        assertThat(entityManager.createQuery(
                "select count(a) from TransportArret a "
                        + "where a.transport.id = :transportId and a.estPrevu = false",
                Long.class)
                .setParameter("transportId", transport.getId())
                .getSingleResult()).isZero();
    }

    @Test
    void refuseLesOperationsEtLeRejeuDepuisUneAutreAgenceSansCombinerLesRoles() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());
        Transport transport = transportService.creerTransport(fixture.demandeTransport());
        TransportArret depart = transport.getArrets().get(0);
        transportService.enregistrerPassageArret(depart.getId());
        String cle = UUID.randomUUID().toString();
        TransportArret arretHorsPlan = transportService.ajouterArretHorsItineraire(
                transport.getId(), fixture.lieuHorsPlan.getId(), cle);

        Utilisateur agentAutreAgence = creerUtilisateurAvecRole(
                "AGENT_ENREGISTREMENT", fixture.agenceIntermediaire);
        ajouterAffectation(agentAutreAgence, "AGENT_STOCK", fixture.agenceDepart);
        authentifier(agentAutreAgence.getEmail());

        assertThatThrownBy(() -> transportService.creerTransport(fixture.demandeTransport()))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> transportService.enregistrerPassageArret(
                transport.getArrets().get(1).getId()))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> transportService.ajouterArretHorsItineraire(
                transport.getId(), fixture.lieuHorsPlan.getId(), cle))
                .isInstanceOf(AccessDeniedException.class);

        assertThat(depart.getDateReelle()).isNotNull();
        assertThat(arretHorsPlan.getId()).isNotNull();
        assertThat(entityManager.createQuery(
                "select count(a) from TransportArret a "
                        + "where a.transport.id = :transportId and a.estPrevu = false",
                Long.class)
                .setParameter("transportId", transport.getId())
                .getSingleResult()).isEqualTo(1L);
    }

    @Test
    void autoriseAdministrateurGlobalEtRefuseLesNouvellesOperationsSiAgenceInactive() {
        Fixture fixture = creerFixture();
        Utilisateur administrateur = creerUtilisateurAvecRole("ADMINISTRATEUR", null);
        authentifier(administrateur.getEmail());

        Transport transport = transportService.creerTransport(fixture.demandeTransport());
        assertThat(transport.getStatut()).isEqualTo("PLANIFIE");
        TransportArret depart = transport.getArrets().get(0);
        transportService.enregistrerPassageArret(depart.getId());
        String cle = UUID.randomUUID().toString();
        TransportArret arretHorsPlan = transportService.ajouterArretHorsItineraire(
                transport.getId(), fixture.lieuHorsPlan.getId(), cle);

        fixture.agenceDepart.setStatut("INACTIVE");
        entityManager.flush();

        assertThatThrownBy(() -> transportService.creerTransport(fixture.demandeTransport()))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> transportService.enregistrerPassageArret(depart.getId()))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> transportService.ajouterArretHorsItineraire(
                transport.getId(), fixture.lieuHorsPlan.getId(), cle))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(arretHorsPlan.getId()).isNotNull();
        assertThat(entityManager.createQuery(
                "select count(a) from TransportArret a "
                        + "where a.transport.id = :transportId and a.estPrevu = false",
                Long.class)
                .setParameter("transportId", transport.getId())
                .getSingleResult()).isEqualTo(1L);
    }

    @Test
    void autoriseAgentEnregistrementDansLagenceOrigineEtRefuseLeDoublon() {
        Fixture fixture = creerFixture();
        Utilisateur agent = creerUtilisateurAvecRole(
                "AGENT_ENREGISTREMENT", fixture.agenceDepart);
        authentifier(agent.getEmail());
        Transport transport = transportService.creerTransport(fixture.demandeTransport());
        TransportArret arrivee = transport.getArrets().get(2);

        ColisTransport participation = colisTransportService.creerParticipation(
                fixture.colis.getId(), transport.getId(), arrivee.getId(), 2, null);
        Long participationsApresCreation = entityManager.createQuery(
                "select count(p) from ColisTransport p", Long.class).getSingleResult();

        assertThat(participation.getId()).isNotNull();
        assertThatThrownBy(() -> colisTransportService.creerParticipation(
                fixture.colis.getId(), transport.getId(), arrivee.getId(), 2, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("existe déjà");
        assertThat(entityManager.createQuery(
                "select count(p) from ColisTransport p", Long.class).getSingleResult())
                .isEqualTo(participationsApresCreation);
    }

    @Test
    void autoriseAdministrateurGlobalPourCreerUneParticipation() {
        Fixture fixture = creerFixture();
        Utilisateur administrateur = creerUtilisateurAvecRole("ADMINISTRATEUR", null);
        authentifier(administrateur.getEmail());
        Transport transport = transportService.creerTransport(fixture.demandeTransport());

        ColisTransport participation = colisTransportService.creerParticipation(
                fixture.colis.getId(), transport.getId(),
                transport.getArrets().get(2).getId(), 2, null);

        assertThat(participation.getId()).isNotNull();
    }

    @Test
    void refuseLaCreationDeParticipationPourUnRoleNonAutorise() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());
        Transport transport = transportService.creerTransport(fixture.demandeTransport());
        Utilisateur agentStock = creerUtilisateurAvecRole(
                "AGENT_STOCK", fixture.agenceDepart);
        authentifier(agentStock.getEmail());
        Long participationsAvant = entityManager.createQuery(
                "select count(p) from ColisTransport p", Long.class).getSingleResult();

        assertThatThrownBy(() -> colisTransportService.creerParticipation(
                fixture.colis.getId(), transport.getId(),
                transport.getArrets().get(2).getId(), 2, null))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(entityManager.createQuery(
                "select count(p) from ColisTransport p", Long.class).getSingleResult())
                .isEqualTo(participationsAvant);
    }

    @Test
    void refuseLeRoleAffecteAuDepartDuTransportSiOrigineExpeditionDifferente() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());
        Transport transport = transportService.creerTransport(fixture.demandeTransport());
        fixture.colis.getExpedition().setAgenceOrigine(fixture.agenceFinale);
        entityManager.flush();
        Utilisateur agentDepart = creerUtilisateurAvecRole(
                "AGENT_ENREGISTREMENT", fixture.agenceDepart);
        authentifier(agentDepart.getEmail());
        Long participationsAvant = entityManager.createQuery(
                "select count(p) from ColisTransport p", Long.class).getSingleResult();

        assertThatThrownBy(() -> colisTransportService.creerParticipation(
                fixture.colis.getId(), transport.getId(),
                transport.getArrets().get(2).getId(), 2, null))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(entityManager.createQuery(
                "select count(p) from ColisTransport p", Long.class).getSingleResult())
                .isEqualTo(participationsAvant);
    }

    @Test
    void refuseLeRoleAffecteUniquementALAgenceFinaleDuTransport() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());
        Transport transport = transportService.creerTransport(fixture.demandeTransport());
        Utilisateur agentDestination = creerUtilisateurAvecRole(
                "AGENT_ENREGISTREMENT", fixture.agenceFinale);
        authentifier(agentDestination.getEmail());
        Long participationsAvant = entityManager.createQuery(
                "select count(p) from ColisTransport p", Long.class).getSingleResult();

        assertThatThrownBy(() -> colisTransportService.creerParticipation(
                fixture.colis.getId(), transport.getId(),
                transport.getArrets().get(2).getId(), 2, null))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(entityManager.createQuery(
                "select count(p) from ColisTransport p", Long.class).getSingleResult())
                .isEqualTo(participationsAvant);
    }

    @Test
    void refuseUnAdministrateurAvecUneAffectationAgenceMaisNonGlobale() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());
        Transport transport = transportService.creerTransport(fixture.demandeTransport());
        Utilisateur administrateurAgence = creerUtilisateurAvecRole(
                "ADMINISTRATEUR", fixture.agenceDepart);
        authentifier(administrateurAgence.getEmail());
        Long participationsAvant = entityManager.createQuery(
                "select count(p) from ColisTransport p", Long.class).getSingleResult();

        assertThatThrownBy(() -> colisTransportService.creerParticipation(
                fixture.colis.getId(), transport.getId(),
                transport.getArrets().get(2).getId(), 2, null))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(entityManager.createQuery(
                "select count(p) from ColisTransport p", Long.class).getSingleResult())
                .isEqualTo(participationsAvant);
    }

    @Test
    void refuseUneAffectationExpiree() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());
        Transport transport = transportService.creerTransport(fixture.demandeTransport());
        Utilisateur agent = creerUtilisateurAvecRole(
                "AGENT_ENREGISTREMENT", fixture.agenceDepart);
        Affectation affectation = entityManager.createQuery(
                        "select a from Affectation a "
                                + "where a.utilisateur.id = :utilisateurId "
                                + "and a.role.code = 'AGENT_ENREGISTREMENT' "
                                + "and a.agence.id = :agenceId",
                        Affectation.class)
                .setParameter("utilisateurId", agent.getId())
                .setParameter("agenceId", fixture.agenceDepart.getId())
                .getSingleResult();
        affectation.setDateFin(LocalDateTime.now().minusDays(1));
        entityManager.flush();
        authentifier(agent.getEmail());
        Long participationsAvant = entityManager.createQuery(
                "select count(p) from ColisTransport p", Long.class).getSingleResult();

        assertThatThrownBy(() -> colisTransportService.creerParticipation(
                fixture.colis.getId(), transport.getId(),
                transport.getArrets().get(2).getId(), 2, null))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(entityManager.createQuery(
                "select count(p) from ColisTransport p", Long.class).getSingleResult())
                .isEqualTo(participationsAvant);
    }

    @Test
    void refuseUneAffectationInactiveOuUneAgenceOrigineInactive() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());
        Transport transport = transportService.creerTransport(fixture.demandeTransport());
        Utilisateur agent = creerUtilisateurAvecRole(
                "AGENT_ENREGISTREMENT", fixture.agenceDepart);
        Affectation affectation = entityManager.createQuery(
                        "select a from Affectation a "
                                + "where a.utilisateur.id = :utilisateurId "
                                + "and a.role.code = 'AGENT_ENREGISTREMENT' "
                                + "and a.agence.id = :agenceId",
                        Affectation.class)
                .setParameter("utilisateurId", agent.getId())
                .setParameter("agenceId", fixture.agenceDepart.getId())
                .getSingleResult();
        authentifier(agent.getEmail());
        Long participationsAvant = entityManager.createQuery(
                "select count(p) from ColisTransport p", Long.class).getSingleResult();
        affectation.setStatut("INACTIF");
        entityManager.flush();

        assertThatThrownBy(() -> colisTransportService.creerParticipation(
                fixture.colis.getId(), transport.getId(),
                transport.getArrets().get(2).getId(), 2, null))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(entityManager.createQuery(
                "select count(p) from ColisTransport p", Long.class).getSingleResult())
                .isEqualTo(participationsAvant);

        affectation.setStatut("ACTIF");
        fixture.agenceDepart.setStatut("INACTIVE");
        entityManager.flush();
        Long transportsAvant = entityManager.createQuery(
                "select count(t) from Transport t", Long.class).getSingleResult();

        assertThatThrownBy(() -> transportService.creerTransport(
                fixture.demandeTransport("TR-" + UUID.randomUUID())))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> colisTransportService.creerParticipation(
                fixture.colis.getId(), transport.getId(),
                transport.getArrets().get(2).getId(), 2, null))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(entityManager.createQuery(
                "select count(t) from Transport t", Long.class).getSingleResult())
                .isEqualTo(transportsAvant);
        assertThat(entityManager.createQuery(
                "select count(p) from ColisTransport p", Long.class).getSingleResult())
                .isEqualTo(participationsAvant);
    }

    @Test
    void autoriseUneOperationSansEmplacementDansUneAgenceAffectee() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());
        OperationPreparation preparation = preparerOperationAuLieuIntermediaire(fixture);

        assertThatThrownBy(() -> operationColisService.embarquer(
                preparation.participation().getId(),
                preparation.arretIntermediaire().getId(),
                1,
                null,
                UUID.randomUUID().toString(),
                (Long) null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("agence est obligatoire");

        OperationColis operation = operationColisService.embarquer(
                preparation.participation().getId(),
                preparation.arretIntermediaire().getId(),
                1,
                null,
                UUID.randomUUID().toString(),
                fixture.agenceIntermediaire.getId());

        assertThat(operation.getTypeOperation()).isEqualTo(TypeOperation.EMBARQUEMENT);
        assertThat(operation.getAgence().getId())
                .isEqualTo(fixture.agenceIntermediaire.getId());
        assertThat(nombreOperations(preparation.participation().getId())).isEqualTo(1);
        assertThat(operationColisService.consulterEtat(preparation.participation().getId()))
                .isEqualTo(new EtatColisTransport(1, 0, 1, false));
    }

    @Test
    void refuseUneOperationSansEmplacementDansUneAgenceHorsPerimetre() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());
        OperationPreparation preparation = preparerOperationAuLieuIntermediaire(fixture);
        Lieu lieuEtranger = new Lieu(
                "Lieu-étranger-" + UUID.randomUUID(), "VILLE", null);
        entityManager.persist(lieuEtranger);
        Agence agenceEtrangere = new Agence(
                "Agence-étrangère-" + UUID.randomUUID(),
                "Adresse", "0990000099", "ACTIVE", lieuEtranger);
        entityManager.persist(agenceEtrangere);
        Utilisateur autreUtilisateur = creerUtilisateurAvecRole(
                "AGENT_STOCK", agenceEtrangere);
        authentifier(autreUtilisateur.getEmail());

        assertThatThrownBy(() -> operationColisService.embarquer(
                preparation.participation().getId(),
                preparation.arretIntermediaire().getId(),
                1,
                null,
                UUID.randomUUID().toString(),
                fixture.agenceIntermediaire.getId()))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(nombreOperations(preparation.participation().getId())).isZero();
        assertThat(preparation.participation().getDateEmbarquement()).isNull();
    }

    @Test
    void refuseUnRoleAutreQueAgentStockPourUneOperationSansEmplacement() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());
        OperationPreparation preparation = preparerOperationAuLieuIntermediaire(fixture);
        Utilisateur agentEnregistrement = creerUtilisateurAvecRole(
                "AGENT_ENREGISTREMENT", fixture.agenceIntermediaire);
        authentifier(agentEnregistrement.getEmail());

        assertThatThrownBy(() -> operationColisService.embarquer(
                preparation.participation().getId(),
                preparation.arretIntermediaire().getId(),
                1,
                null,
                UUID.randomUUID().toString(),
                fixture.agenceIntermediaire.getId()))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(nombreOperations(preparation.participation().getId())).isZero();
    }

    @Test
    void refuseUnResponsableAgencePourUneOperationSansEmplacement() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());
        OperationPreparation preparation = preparerOperationAuLieuIntermediaire(fixture);
        Utilisateur responsable = creerUtilisateurAvecRole(
                "RESPONSABLE_AGENCE", fixture.agenceIntermediaire);
        authentifier(responsable.getEmail());

        assertThatThrownBy(() -> operationColisService.embarquer(
                preparation.participation().getId(),
                preparation.arretIntermediaire().getId(),
                1,
                null,
                UUID.randomUUID().toString(),
                fixture.agenceIntermediaire.getId()))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(nombreOperations(preparation.participation().getId())).isZero();
    }

    @Test
    void refuseUneOperationSansEmplacementSiAucuneAgenceNeCorrespondAuLieu() {
        Fixture fixture = creerFixture(false);
        authentifier(fixture.utilisateur.getEmail());
        OperationPreparation preparation = preparerOperationAuLieuIntermediaire(fixture);

        assertThatThrownBy(() -> operationColisService.embarquer(
                preparation.participation().getId(),
                preparation.arretIntermediaire().getId(),
                1,
                null,
                UUID.randomUUID().toString(),
                fixture.agenceDepart.getId()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(nombreOperations(preparation.participation().getId())).isZero();
        assertThat(preparation.participation().getDateEmbarquement()).isNull();
    }

    @Test
    void verifieLesDroitsDansLagenceDemandeeQuandPlusieursAgencesPartagentUnLieu() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());
        OperationPreparation preparation = preparerOperationAuLieuIntermediaire(fixture);
        Agence agencePartageantLeLieu = new Agence(
                "Agence-partage-" + UUID.randomUUID(),
                "Adresse", "0990000096", "ACTIVE",
                fixture.agenceIntermediaire.getLieu());
        entityManager.persist(agencePartageantLeLieu);
        Utilisateur agentAutreAgence = creerUtilisateurAvecRole(
                "AGENT_STOCK", agencePartageantLeLieu);
        authentifier(agentAutreAgence.getEmail());

        assertThatThrownBy(() -> operationColisService.embarquer(
                preparation.participation().getId(),
                preparation.arretIntermediaire().getId(),
                1,
                null,
                UUID.randomUUID().toString(),
                fixture.agenceIntermediaire.getId()))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(nombreOperations(preparation.participation().getId())).isZero();
    }

    @Test
    void determineLagenceDepuisLEmplacementMemeSiLeLieuEstPartage() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());
        Transport transport = transportService.creerTransport(fixture.demandeTransport());
        TransportArret depart = transport.getArrets().get(0);
        TransportArret arrivee = transport.getArrets().get(2);
        transportService.enregistrerPassageArret(depart.getId());
        ColisTransport participation = colisTransportService.creerParticipation(
                fixture.colis.getId(), transport.getId(), arrivee.getId(), 1, null);
        Agence agencePartageantLeLieu = new Agence(
                "Agence-stock-partage-" + UUID.randomUUID(),
                "Adresse", "0990000094", "ACTIVE",
                fixture.agenceDepart.getLieu());
        entityManager.persist(agencePartageantLeLieu);
        Utilisateur agentAgencePartagee = creerUtilisateurAvecRole(
                "AGENT_STOCK", agencePartageantLeLieu);
        authentifier(agentAgencePartagee.getEmail());
        Emplacement source = emplacementService.creer(
                agencePartageantLeLieu.getId(),
                "SHARED-SOURCE-" + UUID.randomUUID(),
                "Source partagée",
                null);
        mouvementStockService.creer(
                TypeMouvement.ENTREE,
                fixture.colis.getId(),
                1,
                null,
                source.getId(),
                null,
                null,
                "stock-shared-source-" + UUID.randomUUID());

        OperationColis operation = operationColisService.embarquer(
                participation.getId(),
                depart.getId(),
                1,
                source.getId(),
                null,
                UUID.randomUUID().toString());
        assertThat(operation.getAgence().getId()).isEqualTo(agencePartageantLeLieu.getId());
        List<MouvementStock> mouvements = mouvementStockRepository
                .findByOperation_IdOrderByDateMouvementAscIdAsc(operation.getId());
        assertThat(mouvements).hasSize(1);
        assertThat(mouvements.get(0).getEmplacementDepart().getAgence().getId())
                .isEqualTo(agencePartageantLeLieu.getId());
    }

    @Test
    void autoriseUnAdministrateurGlobalPourUneOperationSansEmplacement() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());
        OperationPreparation preparation = preparerOperationAuLieuIntermediaire(fixture);
        Utilisateur administrateur = creerUtilisateurAvecRole("ADMINISTRATEUR", null);
        authentifier(administrateur.getEmail());

        OperationColis operation = operationColisService.embarquer(
                preparation.participation().getId(),
                preparation.arretIntermediaire().getId(),
                1,
                null,
                UUID.randomUUID().toString(),
                fixture.agenceIntermediaire.getId());

        assertThat(operation.getTypeOperation()).isEqualTo(TypeOperation.EMBARQUEMENT);
        assertThat(nombreOperations(preparation.participation().getId())).isEqualTo(1);
    }

    @Test
    void refuseUneNouvelleOperationDUnAdministrateurGlobalDansUneAgenceInactive() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());
        OperationPreparation preparation = preparerOperationAuLieuIntermediaire(fixture);
        fixture.agenceIntermediaire.setStatut("INACTIVE");
        Utilisateur administrateur = creerUtilisateurAvecRole("ADMINISTRATEUR", null);
        authentifier(administrateur.getEmail());

        assertThatThrownBy(() -> operationColisService.embarquer(
                preparation.participation().getId(),
                preparation.arretIntermediaire().getId(),
                1,
                null,
                UUID.randomUUID().toString(),
                fixture.agenceIntermediaire.getId()))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(nombreOperations(preparation.participation().getId())).isZero();
    }

    @Test
    void autoriseLaConsultationDepuisLagenceDeDepart() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());
        ColisTransport participation = creerParticipation(fixture);
        Utilisateur agentDepart = creerUtilisateurAvecRole(
                "AGENT_STOCK", fixture.agenceDepart);
        authentifier(agentDepart.getEmail());

        assertThat(operationColisService.consulterEtat(participation.getId()))
                .isEqualTo(new EtatColisTransport(0, 0, 0, false));
    }

    @Test
    void autoriseLaConsultationDepuisLagenceDeDestination() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());
        ColisTransport participation = creerParticipation(fixture);
        Utilisateur agentDestination = creerUtilisateurAvecRole(
                "AGENT_STOCK", fixture.agenceFinale);
        authentifier(agentDestination.getEmail());

        assertThat(operationColisService.consulterEtat(participation.getId()))
                .isEqualTo(new EtatColisTransport(0, 0, 0, false));
    }

    @Test
    void refuseLaConsultationDepuisUneAgenceEtrangere() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());
        ColisTransport participation = creerParticipation(fixture);
        Lieu lieuEtranger = new Lieu(
                "Lieu-lecture-étranger-" + UUID.randomUUID(), "VILLE", null);
        entityManager.persist(lieuEtranger);
        Agence agenceEtrangere = new Agence(
                "Agence-lecture-étrangère-" + UUID.randomUUID(),
                "Adresse", "0990000098", "ACTIVE", lieuEtranger);
        entityManager.persist(agenceEtrangere);
        Utilisateur autreUtilisateur = creerUtilisateurAvecRole(
                "AGENT_STOCK", agenceEtrangere);
        authentifier(autreUtilisateur.getEmail());

        assertThatThrownBy(() -> operationColisService.consulterEtat(participation.getId()))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void autoriseLaConsultationHistoriqueDepuisUneAgenceInactive() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());
        ColisTransport participation = creerParticipation(fixture);
        Utilisateur agentDepart = creerUtilisateurAvecRole(
                "AGENT_STOCK", fixture.agenceDepart);
        fixture.agenceDepart.setStatut("INACTIVE");
        authentifier(agentDepart.getEmail());

        assertThat(operationColisService.consulterEtat(participation.getId()))
                .isEqualTo(new EtatColisTransport(0, 0, 0, false));
    }

    @Test
    void refuseUneOperationSansEmplacementSansAuthentification() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());
        OperationPreparation preparation = preparerOperationAuLieuIntermediaire(fixture);
        SecurityContextHolder.clearContext();

        assertThatThrownBy(() -> operationColisService.embarquer(
                preparation.participation().getId(),
                preparation.arretIntermediaire().getId(),
                1,
                null,
                UUID.randomUUID().toString(),
                fixture.agenceIntermediaire.getId()))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(nombreOperations(preparation.participation().getId())).isZero();
    }

    @Test
    void refuseLeRejeuIdempotentSiLActeurNaPlusLAffectationDuLieu() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());
        OperationPreparation preparation = preparerOperationAuLieuIntermediaire(fixture);
        String cle = UUID.randomUUID().toString();
        OperationColis operation = operationColisService.embarquer(
                preparation.participation().getId(),
                preparation.arretIntermediaire().getId(),
                1,
                null,
                cle,
                fixture.agenceIntermediaire.getId());
        Affectation affectation = entityManager.createQuery(
                        "select a from Affectation a "
                                + "where a.utilisateur.id = :utilisateurId "
                                + "and a.agence.id = :agenceId "
                                + "and a.role.code = 'AGENT_STOCK'",
                        Affectation.class)
                .setParameter("utilisateurId", fixture.utilisateur.getId())
                .setParameter("agenceId", fixture.agenceIntermediaire.getId())
                .getSingleResult();
        affectation.setStatut("INACTIF");
        entityManager.flush();

        assertThatThrownBy(() -> operationColisService.embarquer(
                preparation.participation().getId(),
                preparation.arretIntermediaire().getId(),
                1,
                null,
                cle,
                fixture.agenceIntermediaire.getId()))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> operationColisService.embarquer(
                preparation.participation().getId(),
                preparation.arretIntermediaire().getId(),
                2,
                "Commande différente",
                cle,
                fixture.agenceIntermediaire.getId()))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(nombreOperations(preparation.participation().getId())).isEqualTo(1);
        assertThat(operation.getId()).isNotNull();
    }

    @Test
    void refuseLeRejeuIdempotentAvecUneAgenceDifferenteDuMemeLieu() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());
        OperationPreparation preparation = preparerOperationAuLieuIntermediaire(fixture);
        String cle = UUID.randomUUID().toString();
        OperationColis operation = operationColisService.embarquer(
                preparation.participation().getId(),
                preparation.arretIntermediaire().getId(),
                1,
                null,
                cle,
                fixture.agenceIntermediaire.getId());
        Agence agencePartageantLeLieu = new Agence(
                "Agence-rejeu-" + UUID.randomUUID(),
                "Adresse", "0990000095", "ACTIVE",
                fixture.agenceIntermediaire.getLieu());
        entityManager.persist(agencePartageantLeLieu);

        assertThatThrownBy(() -> operationColisService.embarquer(
                preparation.participation().getId(),
                preparation.arretIntermediaire().getId(),
                1,
                null,
                cle,
                agencePartageantLeLieu.getId()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("autre agence");
        assertThat(operation.getAgence().getId())
                .isEqualTo(fixture.agenceIntermediaire.getId());
        assertThat(nombreOperations(preparation.participation().getId())).isEqualTo(1);
    }

    @Test
    void refuseLeRejeuIdempotentAvecUnAutreActeurAutoriseDansLaMemeAgence() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());
        Transport transport = transportService.creerTransport(fixture.demandeTransport());
        TransportArret depart = transport.getArrets().get(0);
        TransportArret arrivee = transport.getArrets().get(2);
        transportService.enregistrerPassageArret(depart.getId());
        Emplacement source = emplacementService.creer(
                fixture.agenceDepart.getId(),
                "ACTOR-SOURCE-" + UUID.randomUUID(),
                "Source acteur",
                null);
        mouvementStockService.creer(
                TypeMouvement.ENTREE,
                fixture.colis.getId(),
                2,
                null,
                source.getId(),
                null,
                null,
                "stock-actor-replay-" + UUID.randomUUID());
        ColisTransport participation = colisTransportService.creerParticipation(
                fixture.colis.getId(), transport.getId(), arrivee.getId(), 2, null);
        String cle = UUID.randomUUID().toString();
        OperationColis operationInitiale = operationColisService.embarquer(
                participation.getId(),
                depart.getId(),
                1,
                source.getId(),
                null,
                cle);
        List<MouvementStock> mouvementsInitiaux =
                mouvementStockRepository.findByOperation_IdOrderByDateMouvementAscIdAsc(
                        operationInitiale.getId());
        assertThat(mouvementsInitiaux).hasSize(1);
        Long mouvementInitialId = mouvementsInitiaux.get(0).getId();

        Utilisateur autreActeur = creerUtilisateurAvecRole(
                "AGENT_STOCK", fixture.agenceDepart);
        authentifier(autreActeur.getEmail());

        assertThatThrownBy(() -> operationColisService.embarquer(
                participation.getId(),
                depart.getId(),
                1,
                source.getId(),
                null,
                cle))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("commande différente");
        assertThat(operationInitiale.getUtilisateur().getId())
                .isEqualTo(fixture.utilisateur.getId());
        assertThat(operationInitiale.getAgence().getId())
                .isEqualTo(fixture.agenceDepart.getId());
        assertThat(operationInitiale.getQuantiteConcernee()).isEqualTo(1);
        assertThat(operationInitiale.getCleIdempotence()).isEqualTo(cle);
        assertThat(nombreOperations(participation.getId())).isEqualTo(1);
        List<MouvementStock> mouvementsApresRejeu =
                mouvementStockRepository.findByOperation_IdOrderByDateMouvementAscIdAsc(
                        operationInitiale.getId());
        assertThat(mouvementsApresRejeu).hasSize(1);
        assertThat(mouvementsApresRejeu.get(0).getId()).isEqualTo(mouvementInitialId);
    }

    @Test
    void refuseUneEntreeStockDansUneAgenceInactiveSansPersisterLeDechargement() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());
        OperationPreparation preparation = preparerOperationAuLieuIntermediaire(fixture);
        operationColisService.embarquer(
                preparation.participation().getId(),
                preparation.arretIntermediaire().getId(),
                2,
                null,
                UUID.randomUUID().toString(),
                fixture.agenceIntermediaire.getId());
        transportService.enregistrerPassageArret(preparation.arrivee().getId());
        Emplacement destination = emplacementService.creer(
                fixture.agenceFinale.getId(),
                "INACTIVE-DEST-" + UUID.randomUUID(),
                "Destination",
                null);
        fixture.agenceFinale.setStatut("INACTIVE");

        assertThatThrownBy(() -> operationColisService.decharger(
                preparation.participation().getId(),
                preparation.arrivee().getId(),
                2,
                true,
                destination.getId(),
                null,
                UUID.randomUUID().toString()))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(nombreOperations(preparation.participation().getId())).isEqualTo(1);
        assertThat(mouvementStockRepository.findByColis_IdOrderByDateMouvementAscIdAsc(
                fixture.colis.getId())).isEmpty();
        assertThat(preparation.participation().getDateDechargement()).isNull();
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void embarqueDepuisUnStockExistantDansUneAgenceInactive() {
        TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);
        Fixture fixture = transactionTemplate.execute(status -> creerFixture());
        authentifier(fixture.utilisateur.getEmail());
        Transport transport = transportService.creerTransport(fixture.demandeTransport());
        TransportArret depart = transport.getArrets().get(0);
        transportService.enregistrerPassageArret(depart.getId());
        Emplacement source = emplacementService.creer(
                fixture.agenceDepart.getId(),
                "INACTIVE-SRC-" + UUID.randomUUID(),
                "Source",
                null);
        mouvementStockService.creer(
                TypeMouvement.ENTREE,
                fixture.colis.getId(),
                2,
                null,
                source.getId(),
                null,
                null,
                "stock-initial-" + UUID.randomUUID());
        ColisTransport participation = colisTransportService.creerParticipation(
                fixture.colis.getId(),
                transport.getId(),
                transport.getArrets().get(2).getId(),
                2,
                null);
        transactionTemplate.execute(status -> {
            entityManager.find(Agence.class, fixture.agenceDepart.getId())
                    .setStatut("INACTIVE");
            return null;
        });

        OperationColis operation = operationColisService.embarquer(
                participation.getId(),
                depart.getId(),
                1,
                source.getId(),
                null,
                UUID.randomUUID().toString());
        assertThat(operation.getAgence().getId()).isEqualTo(fixture.agenceDepart.getId());
        OperationColis rejouee = operationColisService.embarquer(
                participation.getId(),
                depart.getId(),
                1,
                source.getId(),
                null,
                operation.getCleIdempotence());

        Long compteOperations = transactionTemplate.execute(status ->
                nombreOperations(participation.getId()));
        Long soldeSource = transactionTemplate.execute(status ->
                mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                        fixture.colis.getId(), source.getId()));
        LocalDateTime dateEmbarquement = transactionTemplate.execute(status ->
                entityManager.find(ColisTransport.class, participation.getId())
                        .getDateEmbarquement());
        assertThat(rejouee.getId()).isEqualTo(operation.getId());
        assertThat(compteOperations).isEqualTo(1L);
        assertThat(soldeSource).isEqualTo(1L);
        assertThat(dateEmbarquement).isNotNull();
        transactionTemplate.execute(status -> {
            List<MouvementStock> mouvements = mouvementStockRepository
                    .findByOperation_IdOrderByDateMouvementAscIdAsc(operation.getId());
            assertThat(mouvements).hasSize(1);
            assertThat(mouvements.get(0).getTypeMouvement())
                    .isEqualTo(TypeMouvement.SORTIE);
            assertThat(mouvements.get(0).getQuantite()).isEqualTo(1);
            assertThat(mouvements.get(0).getEmplacementDepart().getId())
                    .isEqualTo(source.getId());
            return null;
        });
    }

    @Test
    void gereEmbarquementDechargementTemporaireReembarquementEtCloture() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());
        Transport transport = transportService.creerTransport(fixture.demandeTransport());
        TransportArret depart = transport.getArrets().get(0);
        TransportArret intermediaire = transport.getArrets().get(1);
        TransportArret arrivee = transport.getArrets().get(2);
        transportService.enregistrerPassageArret(depart.getId());
        transportService.enregistrerPassageArret(intermediaire.getId());

        ColisTransport participation = colisTransportService.creerParticipation(
                fixture.colis.getId(), transport.getId(), arrivee.getId(), 2, null);
        OperationColis embarquement = operationColisService.embarquer(
                participation.getId(), intermediaire.getId(), 2, null,
                UUID.randomUUID().toString(), fixture.agenceIntermediaire.getId());
        OperationColis dechargementTemporaire = operationColisService.decharger(
                participation.getId(), intermediaire.getId(), 2, false, null,
                UUID.randomUUID().toString(), fixture.agenceIntermediaire.getId());
        OperationColis reembarquement = operationColisService.reembarquer(
                participation.getId(), intermediaire.getId(), 2, null,
                UUID.randomUUID().toString(), fixture.agenceIntermediaire.getId());
        transportService.enregistrerPassageArret(arrivee.getId());
        OperationColis dechargementDefinitif = operationColisService.decharger(
                participation.getId(), arrivee.getId(), 2, true, null,
                UUID.randomUUID().toString(), fixture.agenceFinale.getId());

        EtatColisTransport etat = operationColisService.consulterEtat(participation.getId());
        assertThat(embarquement.getTypeOperation()).isEqualTo(TypeOperation.EMBARQUEMENT);
        assertThat(dechargementTemporaire.isClotureParticipation()).isFalse();
        assertThat(reembarquement.getTypeOperation()).isEqualTo(TypeOperation.REEMBARQUEMENT);
        assertThat(dechargementDefinitif.isClotureParticipation()).isTrue();
        assertThat(dechargementDefinitif.getDateOperation()).isNotNull();
        assertThat(etat).isEqualTo(new EtatColisTransport(4, 4, 0, true));
        assertThat(participation.getDateEmbarquement()).isNotNull();
        assertThat(participation.getDateDechargement()).isNotNull();
        assertThat(participation.getArretReel()).isEqualTo(arrivee);
        assertThat(mouvementStockRepository.findByColis_IdOrderByDateMouvementAscIdAsc(
                fixture.colis.getId())).isEmpty();
    }

    @Test
    void embarquementDepuisUnEmplacementCreeUneSortieEtLeRejeuNeDupliquePas() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());
        Transport transport = transportService.creerTransport(fixture.demandeTransport());
        TransportArret depart = transport.getArrets().get(0);
        TransportArret arrivee = transport.getArrets().get(2);
        transportService.enregistrerPassageArret(depart.getId());
        Emplacement source = emplacementService.creer(
                fixture.agenceDepart.getId(), "DEPOT-SRC", "Source", null);
        mouvementStockService.creer(
                TypeMouvement.ENTREE, fixture.colis.getId(), 3, null,
                source.getId(), null, null, "stock-initial-" + UUID.randomUUID());
        ColisTransport participation = colisTransportService.creerParticipation(
                fixture.colis.getId(), transport.getId(), arrivee.getId(), 3, null);
        Emplacement autreSource = emplacementService.creer(
                fixture.agenceDepart.getId(), "DEPOT-AUTRE", "Autre source", null);
        fixture.agenceDepart.setStatut("INACTIVE");
        String cle = UUID.randomUUID().toString();

        OperationColis operation = operationColisService.embarquer(
                participation.getId(), depart.getId(), 2, source.getId(), null, cle);
        OperationColis rejouee = operationColisService.embarquer(
                participation.getId(), depart.getId(), 2, source.getId(), null, cle);

        assertThat(rejouee.getId()).isEqualTo(operation.getId());
        assertThatThrownBy(() -> operationColisService.embarquer(
                participation.getId(), depart.getId(), 2,
                autreSource.getId(), null, cle))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("commande Stock différente");
        List<MouvementStock> mouvementsOperation =
                mouvementStockRepository.findByOperation_IdOrderByDateMouvementAscIdAsc(
                        operation.getId());
        assertThat(mouvementsOperation).hasSize(1);
        assertThat(mouvementsOperation.get(0).getTypeMouvement())
                .isEqualTo(TypeMouvement.SORTIE);
        assertThat(mouvementsOperation.get(0).getQuantite()).isEqualTo(2);
        assertThat(mouvementsOperation.get(0).getEmplacementDepart().getId())
                .isEqualTo(source.getId());
        assertThat(mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                fixture.colis.getId(), source.getId())).isEqualTo(1L);
        assertThat(operationColisService.consulterEtat(participation.getId()))
                .isEqualTo(new EtatColisTransport(2, 0, 2, false));
    }

    @Test
    void dechargementDansUnEmplacementCreeUneEntreeLieeAOperation() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());
        Transport transport = transportService.creerTransport(fixture.demandeTransport());
        TransportArret arrivee = transport.getArrets().get(2);
        transportService.enregistrerPassageArret(transport.getArrets().get(0).getId());
        transportService.enregistrerPassageArret(transport.getArrets().get(1).getId());
        ColisTransport participation = colisTransportService.creerParticipation(
                fixture.colis.getId(), transport.getId(), arrivee.getId(), 3, null);
        operationColisService.embarquer(
                participation.getId(), transport.getArrets().get(1).getId(),
                3, null, UUID.randomUUID().toString(),
                fixture.agenceIntermediaire.getId());
        transportService.enregistrerPassageArret(arrivee.getId());
        Emplacement destination = emplacementService.creer(
                fixture.agenceFinale.getId(), "ARRIVEE-STOCK", "Réception", null);

        OperationColis dechargement = operationColisService.decharger(
                participation.getId(), arrivee.getId(), 3, true,
                destination.getId(), null, UUID.randomUUID().toString());

        assertThat(dechargement.getAgence().getId())
                .isEqualTo(fixture.agenceFinale.getId());
        List<MouvementStock> mouvements =
                mouvementStockRepository.findByOperation_IdOrderByDateMouvementAscIdAsc(
                        dechargement.getId());
        assertThat(mouvements).hasSize(1);
        assertThat(mouvements.get(0).getTypeMouvement()).isEqualTo(TypeMouvement.ENTREE);
        assertThat(mouvements.get(0).getEmplacementArrivee().getId())
                .isEqualTo(destination.getId());
        assertThat(mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                fixture.colis.getId(), destination.getId())).isEqualTo(3L);
        assertThat(operationColisService.consulterEtat(participation.getId()))
                .isEqualTo(new EtatColisTransport(3, 3, 0, true));
    }

    @Test
    void reembarquementDepuisUnEmplacementCreeUneSortieEtConserveLeSoldeABord() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());
        Transport transport = transportService.creerTransport(fixture.demandeTransport());
        TransportArret depart = transport.getArrets().get(0);
        TransportArret intermediaire = transport.getArrets().get(1);
        transportService.enregistrerPassageArret(depart.getId());
        transportService.enregistrerPassageArret(intermediaire.getId());
        Agence agenceIntermediaire = fixture.agenceIntermediaire;
        Emplacement emplacement = emplacementService.creer(
                agenceIntermediaire.getId(), "INTER-SRC", "Stock intermédiaire", null);
        ColisTransport participation = colisTransportService.creerParticipation(
                fixture.colis.getId(), transport.getId(),
                transport.getArrets().get(2).getId(), 2, null);
        operationColisService.embarquer(
                participation.getId(), intermediaire.getId(), 2, null,
                UUID.randomUUID().toString(), fixture.agenceIntermediaire.getId());
        OperationColis dechargement = operationColisService.decharger(
                participation.getId(), intermediaire.getId(), 2, false,
                emplacement.getId(), null, UUID.randomUUID().toString());
        agenceIntermediaire.setStatut("INACTIVE");

        OperationColis reembarquement = operationColisService.reembarquer(
                participation.getId(), intermediaire.getId(), 2,
                emplacement.getId(), null, UUID.randomUUID().toString());

        assertThat(mouvementStockRepository
                .findByOperation_IdOrderByDateMouvementAscIdAsc(dechargement.getId()))
                .extracting(MouvementStock::getTypeMouvement)
                .containsExactly(TypeMouvement.ENTREE);
        assertThat(mouvementStockRepository
                .findByOperation_IdOrderByDateMouvementAscIdAsc(reembarquement.getId()))
                .extracting(MouvementStock::getTypeMouvement)
                .containsExactly(TypeMouvement.SORTIE);
        assertThat(mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                fixture.colis.getId(), emplacement.getId())).isZero();
        assertThat(operationColisService.consulterEtat(participation.getId()))
                .isEqualTo(new EtatColisTransport(4, 2, 2, false));
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void lechecDuMouvementAnnuleOperationEtMiseAJourDeParticipation() {
        TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);
        Fixture fixture = transactionTemplate.execute(status -> creerFixture());
        authentifier(fixture.utilisateur.getEmail());
        Transport transport = transportService.creerTransport(fixture.demandeTransport());
        TransportArret depart = transport.getArrets().get(0);
        transportService.enregistrerPassageArret(depart.getId());
        Emplacement source = emplacementService.creer(
                fixture.agenceDepart.getId(), "VIDE-SRC", "Emplacement vide", null);
        ColisTransport participation = colisTransportService.creerParticipation(
                fixture.colis.getId(), transport.getId(),
                transport.getArrets().get(2).getId(), 2, null);
        String cle = UUID.randomUUID().toString();

        assertThatThrownBy(() -> operationColisService.embarquer(
                participation.getId(), depart.getId(), 2,
                source.getId(), null, cle))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("insuffisant");

        Long nombreOperations = transactionTemplate.execute(status -> entityManager.createQuery(
                        "select count(o) from OperationColis o "
                                + "where o.colisTransport.id = :participationId",
                        Long.class)
                .setParameter("participationId", participation.getId())
                .getSingleResult());
        ColisTransport participationPersisted = transactionTemplate.execute(
                status -> entityManager.find(ColisTransport.class, participation.getId()));
        Long soldeApresEchec = transactionTemplate.execute(
                status -> mouvementStockRepository.calculerSoldeGlobalGere(
                        fixture.colis.getId()));
        assertThat(nombreOperations).isZero();
        assertThat(participationPersisted.getDateEmbarquement()).isNull();
        assertThat(soldeApresEchec).isZero();
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void unEchecApresLaCreationDuMouvementAnnuleLesDeuxDomaines() {
        TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);
        Fixture fixture = transactionTemplate.execute(status -> creerFixture());
        authentifier(fixture.utilisateur.getEmail());
        Transport transport = transportService.creerTransport(fixture.demandeTransport());
        TransportArret depart = transport.getArrets().get(0);
        transportService.enregistrerPassageArret(depart.getId());
        Emplacement source = emplacementService.creer(
                fixture.agenceDepart.getId(), "ANNULATION-SRC", "Source", null);
        mouvementStockService.creer(
                TypeMouvement.ENTREE, fixture.colis.getId(), 2,
                null, source.getId(), null, null, "avant-echec-" + UUID.randomUUID());
        ColisTransport participation = colisTransportService.creerParticipation(
                fixture.colis.getId(), transport.getId(),
                transport.getArrets().get(2).getId(), 2, null);
        AtomicReference<String> cleMouvementTente = new AtomicReference<>();
        doAnswer(invocation -> {
            cleMouvementTente.set(invocation.getArgument(7));
            invocation.callRealMethod();
            throw new IllegalStateException("Échec après l'écriture Stock.");
        }).when(mouvementStockServiceSpy).creer(
                eq(TypeMouvement.SORTIE), eq(fixture.colis.getId()), eq(2),
                eq(source.getId()), isNull(), anyLong(), isNull(), anyString());

        assertThatThrownBy(() -> operationColisService.embarquer(
                participation.getId(), depart.getId(), 2,
                source.getId(), null, UUID.randomUUID().toString()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("après l'écriture Stock");

        Long nombreOperations = transactionTemplate.execute(status -> entityManager.createQuery(
                        "select count(o) from OperationColis o "
                                + "where o.colisTransport.id = :participationId",
                        Long.class)
                .setParameter("participationId", participation.getId())
                .getSingleResult());
        Long mouvementAnnule = transactionTemplate.execute(status -> entityManager.createQuery(
                        "select count(m) from MouvementStock m "
                                + "where m.cleIdempotence = :cle",
                        Long.class)
                .setParameter("cle", cleMouvementTente.get())
                .getSingleResult());
        ColisTransport participationPersisted = transactionTemplate.execute(
                status -> entityManager.find(ColisTransport.class, participation.getId()));
        Long soldeApresRollback = transactionTemplate.execute(
                status -> mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                        fixture.colis.getId(), source.getId()));
        assertThat(nombreOperations).isZero();
        assertThat(mouvementAnnule).isZero();
        assertThat(participationPersisted.getDateEmbarquement()).isNull();
        assertThat(soldeApresRollback).isEqualTo(2L);
    }

    @Test
    void transfertDirectEntreTransportsNeCreeAucunMouvementStock() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());

        TransferResult transfert = effectuerTransfert(fixture, false);

        assertThat(mouvementStockRepository.findByColis_IdOrderByDateMouvementAscIdAsc(
                fixture.colis.getId())).isEmpty();
        assertThat(operationColisService.consulterEtat(
                transfert.nouvelleParticipation().getId()))
                .isEqualTo(new EtatColisTransport(2, 0, 2, false));
        assertThat(transfert.ancienDechargement().isClotureParticipation()).isTrue();
    }

    @Test
    void transfertAvecPassageParEmplacementCreeEntreePuisSortie() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());

        TransferResult transfert = effectuerTransfert(fixture, true);

        assertThat(mouvementStockRepository
                .findByOperation_IdOrderByDateMouvementAscIdAsc(
                        transfert.ancienDechargement().getId()))
                .extracting(MouvementStock::getTypeMouvement)
                .containsExactly(TypeMouvement.ENTREE);
        assertThat(mouvementStockRepository
                .findByOperation_IdOrderByDateMouvementAscIdAsc(
                        transfert.nouvelEmbarquement().getId()))
                .extracting(MouvementStock::getTypeMouvement)
                .containsExactly(TypeMouvement.SORTIE);
        assertThat(mouvementStockRepository.calculerSoldeParColisEtEmplacement(
                fixture.colis.getId(), transfert.emplacement().getId())).isZero();
    }

    @Test
    void refuseLesOperationsSurUnArretDepasseEtAutoriseCellesSurArretCourant() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());
        Transport transport = transportService.creerTransport(fixture.demandeTransport());
        TransportArret depart = transport.getArrets().get(0);
        TransportArret intermediaire = transport.getArrets().get(1);
        ColisTransport participation = colisTransportService.creerParticipation(
                fixture.colis.getId(), transport.getId(), transport.getArrets().get(2).getId(),
                2, null);
        transportService.enregistrerPassageArret(depart.getId());
        transportService.enregistrerPassageArret(intermediaire.getId());

        assertThatThrownBy(() -> operationColisService.embarquer(
                participation.getId(), depart.getId(), 1, null, UUID.randomUUID().toString(),
                fixture.agenceDepart.getId()))
                .isInstanceOf(IllegalStateException.class);
        OperationColis operation = operationColisService.embarquer(
                participation.getId(), intermediaire.getId(), 1, null,
                UUID.randomUUID().toString(), fixture.agenceIntermediaire.getId());
        assertThat(operation.getTransportArret()).isEqualTo(intermediaire);
    }

    @Test
    void refuseEmbarquementEtNouvelleParticipationApresArrivee() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());
        Transport transport = transportService.creerTransport(fixture.demandeTransport());
        TransportArret arrivee = transport.getArrets().get(2);
        ColisTransport participation = colisTransportService.creerParticipation(
                fixture.colis.getId(), transport.getId(), arrivee.getId(), 2, null);
        for (TransportArret arret : transport.getArrets()) {
            transportService.enregistrerPassageArret(arret.getId());
        }

        assertThatThrownBy(() -> operationColisService.embarquer(
                participation.getId(), arrivee.getId(), 1, null, UUID.randomUUID().toString(),
                fixture.agenceFinale.getId()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("arrivée");
        assertThatThrownBy(() -> colisTransportService.creerParticipation(
                fixture.colis.getId(), transport.getId(), arrivee.getId(), 1, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("transport arrivé");
    }

    @Test
    void idempotenceDesOperationsAutoriseDeuxDechargementsPartielsDistincts() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());
        Transport transport = transportService.creerTransport(fixture.demandeTransport());
        TransportArret depart = transport.getArrets().get(0);
        TransportArret intermediaire = transport.getArrets().get(1);
        transportService.enregistrerPassageArret(depart.getId());
        transportService.enregistrerPassageArret(intermediaire.getId());
        ColisTransport participation = colisTransportService.creerParticipation(
                fixture.colis.getId(), transport.getId(), transport.getArrets().get(2).getId(),
                3, null);

        operationColisService.embarquer(participation.getId(), intermediaire.getId(),
                3, null, UUID.randomUUID().toString(),
                fixture.agenceIntermediaire.getId());
        String cle = UUID.randomUUID().toString();
        OperationColis premier = operationColisService.decharger(
                participation.getId(), intermediaire.getId(), 1, false, "Partiel", cle,
                fixture.agenceIntermediaire.getId());
        OperationColis rejoue = operationColisService.decharger(
                participation.getId(), intermediaire.getId(), 1, false, "Partiel", cle,
                fixture.agenceIntermediaire.getId());
        OperationColis second = operationColisService.decharger(
                participation.getId(), intermediaire.getId(), 1, false, "Partiel",
                UUID.randomUUID().toString(), fixture.agenceIntermediaire.getId());

        assertThat(rejoue.getId()).isEqualTo(premier.getId());
        assertThat(second.getId()).isNotEqualTo(premier.getId());
        assertThat(operationColisService.consulterEtat(participation.getId()))
                .isEqualTo(new EtatColisTransport(3, 2, 1, false));
        assertThatThrownBy(() -> operationColisService.decharger(
                participation.getId(), intermediaire.getId(), 2, false, "Partiel", cle,
                fixture.agenceIntermediaire.getId()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("commande différente");
    }

    @Test
    void refuseLesQuantitesInvalidesLesDepassementsEtLaReouverture() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());
        Transport transport = transportService.creerTransport(fixture.demandeTransport());
        TransportArret depart = transport.getArrets().get(0);
        TransportArret arrivee = transport.getArrets().get(2);
        ColisTransport participation = colisTransportService.creerParticipation(
                fixture.colis.getId(), transport.getId(), arrivee.getId(), 2, null);
        transportService.enregistrerPassageArret(depart.getId());
        TransportArret intermediaire = transport.getArrets().get(1);
        transportService.enregistrerPassageArret(intermediaire.getId());
        operationColisService.embarquer(
                participation.getId(), intermediaire.getId(), 2, null,
                UUID.randomUUID().toString(), fixture.agenceIntermediaire.getId());
        transportService.enregistrerPassageArret(arrivee.getId());
        assertThatThrownBy(() -> operationColisService.decharger(
                participation.getId(), arrivee.getId(), 3, false, null,
                UUID.randomUUID().toString(), fixture.agenceFinale.getId()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(operationColisService.consulterEtat(participation.getId()))
                .isEqualTo(new EtatColisTransport(2, 0, 2, false));

        operationColisService.decharger(participation.getId(), arrivee.getId(), 2, true, null,
                UUID.randomUUID().toString(), fixture.agenceFinale.getId());
        assertThatThrownBy(() -> operationColisService.reembarquer(
                participation.getId(), arrivee.getId(), 1, null, UUID.randomUUID().toString(),
                fixture.agenceFinale.getId()))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void lesDatesReellesNePeuventPasEtreRemplacees() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());
        Transport transport = transportService.creerTransport(fixture.demandeTransport());

        transportService.enregistrerPassageArret(transport.getArrets().get(0).getId());
        LocalDateTime dateDepartEnregistree = transport.getDateDepartReelle();

        assertThat(dateDepartEnregistree).isNotNull();
        assertThatThrownBy(() -> transport.enregistrerDepartReel(
                dateDepartEnregistree.plusMinutes(1)))
                .isInstanceOf(IllegalStateException.class);
        assertThat(transport.getDateDepartReelle()).isEqualTo(dateDepartEnregistree);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void annuleLaCreationDeLarretHorsPlanSiLaSauvegardeAuditEchoue() {
        TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);
        Fixture fixture = transactionTemplate.execute(status -> creerFixture());
        authentifier(fixture.utilisateur.getEmail());
        Transport transport = transportService.creerTransport(fixture.demandeTransport());
        transportService.enregistrerPassageArret(transport.getArrets().get(0).getId());

        doThrow(new IllegalStateException("Échec volontaire de l'audit."))
                .when(journalAuditRepository).save(any(JournalAudit.class));
        assertThatThrownBy(() -> transportService.ajouterArretHorsItineraire(
                transport.getId(), fixture.lieuHorsPlan.getId(), UUID.randomUUID().toString()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Échec volontaire");

        ArgumentCaptor<JournalAudit> auditCapture = ArgumentCaptor.forClass(JournalAudit.class);
        verify(journalAuditRepository).save(auditCapture.capture());
        Long identifiantArretTente = auditCapture.getValue().getIdentifiantCible();
        Long arretsHorsPlan = transactionTemplate.execute(status -> entityManager.createQuery(
                        "select count(a) from TransportArret a "
                                + "where a.transport.id = :transportId and a.estPrevu = false",
                        Long.class)
                .setParameter("transportId", transport.getId())
                .getSingleResult());
        Long auditsArret = transactionTemplate.execute(status -> entityManager.createQuery(
                        "select count(j) from JournalAudit j "
                                + "where j.entiteCible = 'TransportArret' "
                                + "and j.identifiantCible = :id", Long.class)
                .setParameter("id", identifiantArretTente)
                .getSingleResult());

        assertThat(arretsHorsPlan).isZero();
        assertThat(auditsArret).isZero();
    }

    @Test
    void refuseUnArretAssocieAUnAutreTransportEtUneQuantitePrevueNulle() {
        Fixture fixture = creerFixture();
        authentifier(fixture.utilisateur.getEmail());
        Transport premier = transportService.creerTransport(fixture.demandeTransport());
        Transport second = transportService.creerTransport(fixture.demandeTransport(
                "TR-" + UUID.randomUUID()));
        TransportArret arriveePremier = premier.getArrets().get(2);
        TransportArret departSecond = second.getArrets().get(0);
        transportService.enregistrerPassageArret(premier.getArrets().get(0).getId());
        transportService.enregistrerPassageArret(second.getArrets().get(0).getId());

        ColisTransport participation = colisTransportService.creerParticipation(
                fixture.colis.getId(), premier.getId(), arriveePremier.getId(), 1, null);
        assertThatThrownBy(() -> operationColisService.embarquer(
                participation.getId(), departSecond.getId(), 1, null,
                UUID.randomUUID().toString(), fixture.agenceDepart.getId()))
                .isInstanceOf(IllegalArgumentException.class);

        ColisTransport invalide = new ColisTransport(
                fixture.colis, premier, arriveePremier, 0, null);
        assertThat(validator.validate(invalide))
                .extracting(violation -> violation.getPropertyPath().toString())
                .contains("quantitePrevue");
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void lesVerrousEmpechentDeuxReembarquementsConcurrentsIncoherents() throws Exception {
        TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);
        Fixture fixture = transactionTemplate.execute(status -> creerFixture());
        authentifier(fixture.utilisateur.getEmail());

        Transport transport = transportService.creerTransport(fixture.demandeTransport());
        TransportArret depart = transport.getArrets().get(0);
        TransportArret intermediaire = transport.getArrets().get(1);
        transportService.enregistrerPassageArret(depart.getId());
        transportService.enregistrerPassageArret(intermediaire.getId());
        ColisTransport participation = colisTransportService.creerParticipation(
                fixture.colis.getId(), transport.getId(),
                transport.getArrets().get(2).getId(), 2, null);
        operationColisService.embarquer(
                participation.getId(), intermediaire.getId(), 1, null,
                UUID.randomUUID().toString(), fixture.agenceIntermediaire.getId());
        operationColisService.decharger(
                participation.getId(), intermediaire.getId(), 1, false, null,
                UUID.randomUUID().toString(), fixture.agenceIntermediaire.getId());

        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch prets = new CountDownLatch(2);
        CountDownLatch barriereDepart = new CountDownLatch(1);
        try {
            List<Future<Boolean>> resultats = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                resultats.add(executor.submit(() -> {
                    authentifier(fixture.utilisateur.getEmail());
                    prets.countDown();
                    try {
                        if (!barriereDepart.await(5, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("Synchronisation de test expirée.");
                        }
                        operationColisService.reembarquer(
                                participation.getId(), intermediaire.getId(), 2, null,
                                UUID.randomUUID().toString(),
                                fixture.agenceIntermediaire.getId());
                        return true;
                    } catch (IllegalArgumentException | IllegalStateException attendu) {
                        return false;
                    } finally {
                        SecurityContextHolder.clearContext();
                    }
                }));
            }
            assertThat(prets.await(5, TimeUnit.SECONDS)).isTrue();
            barriereDepart.countDown();
            long reussites = resultats.stream()
                    .filter(resultat -> {
                        try {
                            return resultat.get(10, TimeUnit.SECONDS);
                        } catch (Exception exception) {
                            throw new AssertionError(exception);
                        }
                    })
                    .count();

            assertThat(reussites).isEqualTo(1);
            assertThat(operationColisService.consulterEtat(participation.getId()))
                    .isEqualTo(new EtatColisTransport(3, 1, 2, false));
        } finally {
            barriereDepart.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void lesVerrousEmpechentDeuxCreationsConcurrentesDeParticipation() throws Exception {
        TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);
        ParticipationSetup setup = transactionTemplate.execute(status -> {
            Fixture fixture = creerFixture();
            authentifier(fixture.utilisateur.getEmail());
            Transport transport = transportService.creerTransport(fixture.demandeTransport());
            return new ParticipationSetup(
                    fixture.colis.getId(),
                    transport.getId(),
                    transport.getArrets().get(2).getId(),
                    fixture.utilisateur.getEmail());
        });
        SecurityContextHolder.clearContext();

        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch prets = new CountDownLatch(2);
        CountDownLatch barriereDepart = new CountDownLatch(1);
        try {
            List<Future<Boolean>> resultats = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                resultats.add(executor.submit(() -> {
                    prets.countDown();
                    try {
                        if (!barriereDepart.await(5, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("Synchronisation de test expirée.");
                        }
                        transactionTemplate.execute(status -> {
                            authentifier(setup.email());
                            return colisTransportService.creerParticipation(
                                    setup.colisId(),
                                    setup.transportId(),
                                    setup.arretArriveeId(),
                                    2,
                                    null);
                        });
                        return true;
                    } catch (IllegalStateException attendu) {
                        return false;
                    } finally {
                        SecurityContextHolder.clearContext();
                    }
                }));
            }
            assertThat(prets.await(5, TimeUnit.SECONDS)).isTrue();
            barriereDepart.countDown();
            long reussites = resultats.stream()
                    .filter(resultat -> {
                        try {
                            return resultat.get(10, TimeUnit.SECONDS);
                        } catch (Exception exception) {
                            throw new AssertionError(exception);
                        }
                    })
                    .count();

            Long participations = transactionTemplate.execute(status ->
                    entityManager.createQuery(
                                    "select count(p) from ColisTransport p "
                                            + "where p.colis.id = :colisId",
                                    Long.class)
                            .setParameter("colisId", setup.colisId())
                            .getSingleResult());
            assertThat(reussites).isEqualTo(1);
            assertThat(participations).isEqualTo(1L);
        } finally {
            barriereDepart.countDown();
            executor.shutdownNow();
        }
    }

    private Fixture creerFixture() {
        return creerFixture(true);
    }

    private Fixture creerFixture(boolean avecAgenceIntermediaire) {
        String suffixe = UUID.randomUUID().toString();
        LocalDateTime departPrevu = LocalDateTime.now().plusDays(1);
        LocalDateTime arriveePrevue = departPrevu.plusHours(5);

        Lieu lieuDepart = new Lieu("Départ-" + suffixe, "VILLE", null);
        Lieu lieuIntermediaire = new Lieu("Intermédiaire-" + suffixe, "VILLE", null);
        Lieu lieuArrivee = new Lieu("Arrivée-" + suffixe, "VILLE", null);
        Lieu lieuHorsPlan = new Lieu("Hors-plan-" + suffixe, "VILLE", null);
        entityManager.persist(lieuDepart);
        entityManager.persist(lieuIntermediaire);
        entityManager.persist(lieuArrivee);
        entityManager.persist(lieuHorsPlan);

        Agence agenceDepart = new Agence(
                "Agence-D-" + suffixe, "Adresse", "0990000001", "ACTIVE", lieuDepart);
        Agence agenceFinale = new Agence(
                "Agence-A-" + suffixe, "Adresse", "0990000002", "ACTIVE", lieuArrivee);
        entityManager.persist(agenceDepart);
        entityManager.persist(agenceFinale);
        Agence agenceIntermediaire = avecAgenceIntermediaire
                ? new Agence("Agence-I-" + suffixe, "Adresse", "0990000005",
                "ACTIVE", lieuIntermediaire)
                : null;
        if (agenceIntermediaire != null) {
            entityManager.persist(agenceIntermediaire);
        }

        Utilisateur utilisateur = new Utilisateur(
                "Nom", "Postnom", "Prenom", "0990000003",
                suffixe + "@example.test", "hash-test", "ACTIF", LocalDateTime.now());
        entityManager.persist(utilisateur);
        ajouterAffectation(utilisateur, agenceDepart);
        ajouterAffectation(utilisateur, "AGENT_ENREGISTREMENT", agenceDepart);
        ajouterAffectation(utilisateur, agenceFinale);
        ajouterAffectation(utilisateur, "AGENT_ENREGISTREMENT", agenceFinale);
        if (agenceIntermediaire != null) {
            ajouterAffectation(utilisateur, agenceIntermediaire);
        }

        Bus bus = new Bus("BUS-" + suffixe.substring(0, 12),
                "Marque", "Modèle", 30, "ACTIVE");
        entityManager.persist(bus);
        Itineraire itineraire = new Itineraire("Itinéraire-" + suffixe, null, "ACTIF");
        entityManager.persist(itineraire);
        entityManager.persist(new ArretItineraire(
                itineraire, lieuDepart, 1, null, TypeArret.DEPART, null));
        entityManager.persist(new ArretItineraire(
                itineraire, lieuIntermediaire, 2, LocalTime.of(9, 30),
                TypeArret.INTERMEDIAIRE, "Observation planifiée"));
        entityManager.persist(new ArretItineraire(
                itineraire, lieuArrivee, 3, null, TypeArret.ARRIVEE, null));

        Contact contact = new Contact("Nom", "Postnom", "0990000004", "Adresse", lieuDepart);
        entityManager.persist(contact);
        Expedition expedition = new Expedition(
                BigDecimal.ZERO, null, contact, agenceDepart, utilisateur, LocalDateTime.now());
        entityManager.persist(expedition);
        TypeColis typeColis = new TypeColis("Carton-" + suffixe, null, "ACTIVE", null);
        entityManager.persist(typeColis);
        Colis colis = new Colis(
                "COLIS-" + suffixe, "Carton", 5, null, "ENREGISTRE",
                LocalDateTime.now(), null, typeColis, expedition, lieuArrivee, contact, null);
        entityManager.persist(colis);
        entityManager.flush();

        return new Fixture(utilisateur, bus, itineraire, agenceDepart, agenceFinale,
                agenceIntermediaire, lieuHorsPlan, colis, departPrevu, arriveePrevue);
    }

    private void ajouterAffectation(Utilisateur utilisateur, Agence agence) {
        ajouterAffectation(utilisateur, "AGENT_STOCK", agence);
    }

    private void ajouterAffectation(
            Utilisateur utilisateur, String codeRole, Agence agence) {
        Role role = roleRepository.findByCode(codeRole).orElseGet(() -> {
            Role nouveauRole = new Role(codeRole, codeRole, null);
            entityManager.persist(nouveauRole);
            return nouveauRole;
        });
        entityManager.persist(new Affectation(
                LocalDateTime.of(2020, 1, 1, 0, 0),
                null,
                "ACTIF",
                utilisateur,
                role,
                agence));
    }

    private Utilisateur creerUtilisateurAvecRole(String codeRole, Agence agence) {
        String suffixe = UUID.randomUUID().toString();
        Utilisateur utilisateur = new Utilisateur(
                "Agent", "Test", "Test", "0990000097",
                suffixe + "@example.test", "hash-test", "ACTIF", LocalDateTime.now());
        entityManager.persist(utilisateur);
        Role role = roleRepository.findByCode(codeRole).orElseGet(() -> {
            Role nouveauRole = new Role(codeRole, codeRole, null);
            entityManager.persist(nouveauRole);
            return nouveauRole;
        });
        entityManager.persist(new Affectation(
                LocalDateTime.of(2020, 1, 1, 0, 0),
                null,
                "ACTIF",
                utilisateur,
                role,
                agence));
        entityManager.flush();
        return utilisateur;
    }

    private ColisTransport creerParticipation(Fixture fixture) {
        Transport transport = transportService.creerTransport(fixture.demandeTransport());
        return colisTransportService.creerParticipation(
                fixture.colis.getId(),
                transport.getId(),
                transport.getArrets().get(2).getId(),
                2,
                null);
    }

    private OperationPreparation preparerOperationAuLieuIntermediaire(Fixture fixture) {
        Transport transport = transportService.creerTransport(fixture.demandeTransport());
        TransportArret depart = transport.getArrets().get(0);
        TransportArret intermediaire = transport.getArrets().get(1);
        TransportArret arrivee = transport.getArrets().get(2);
        transportService.enregistrerPassageArret(depart.getId());
        transportService.enregistrerPassageArret(intermediaire.getId());
        ColisTransport participation = colisTransportService.creerParticipation(
                fixture.colis.getId(), transport.getId(), arrivee.getId(), 2, null);
        return new OperationPreparation(
                transport, participation, intermediaire, arrivee);
    }

    private Long nombreOperations(Long participationId) {
        return entityManager.createQuery(
                        "select count(o) from OperationColis o "
                                + "where o.colisTransport.id = :participationId",
                        Long.class)
                .setParameter("participationId", participationId)
                .getSingleResult();
    }

    private TransferResult effectuerTransfert(Fixture fixture, boolean avecStock) {
        Transport ancienTransport = transportService.creerTransport(
                fixture.demandeTransport("TR-ORIG-" + UUID.randomUUID()));
        TransportArret ancienDepart = ancienTransport.getArrets().get(0);
        TransportArret ancienIntermediaire = ancienTransport.getArrets().get(1);
        TransportArret ancienneArrivee = ancienTransport.getArrets().get(2);
        transportService.enregistrerPassageArret(ancienDepart.getId());
        transportService.enregistrerPassageArret(ancienIntermediaire.getId());
        ColisTransport ancienneParticipation = colisTransportService.creerParticipation(
                fixture.colis.getId(), ancienTransport.getId(),
                ancienneArrivee.getId(), 2, null);
        operationColisService.embarquer(
                ancienneParticipation.getId(), ancienIntermediaire.getId(), 2,
                null, UUID.randomUUID().toString(),
                fixture.agenceIntermediaire.getId());

        Emplacement emplacement = avecStock
                ? emplacementService.creer(fixture.agenceFinale.getId(),
                        "TRANSFERT-" + UUID.randomUUID(), "Transit", null)
                : null;
        transportService.enregistrerPassageArret(ancienneArrivee.getId());
        OperationColis ancienDechargement = avecStock
                ? operationColisService.decharger(
                        ancienneParticipation.getId(), ancienneArrivee.getId(), 2,
                        true, emplacement.getId(), null, UUID.randomUUID().toString())
                : operationColisService.decharger(
                        ancienneParticipation.getId(), ancienneArrivee.getId(), 2,
                        true, null, UUID.randomUUID().toString(),
                        fixture.agenceFinale.getId());

        LocalDateTime departPrevu = fixture.arriveePrevue.plusDays(1);
        LocalDateTime arriveePrevue = departPrevu.plusHours(5);
        Itineraire itineraireRetour = new Itineraire(
                "Retour-" + UUID.randomUUID(), null, "ACTIF");
        entityManager.persist(itineraireRetour);
        entityManager.persist(new ArretItineraire(
                itineraireRetour, fixture.agenceFinale.getLieu(), 1, null,
                TypeArret.DEPART, null));
        entityManager.persist(new ArretItineraire(
                itineraireRetour, fixture.agenceDepart.getLieu(), 2, null,
                TypeArret.ARRIVEE, null));
        entityManager.flush();
        Transport nouveauTransport = transportService.creerTransport(
                new CreerTransportRequest(
                        "TR-RETOUR-" + UUID.randomUUID(), departPrevu, arriveePrevue,
                        "PLANIFIE", null, fixture.bus.getId(), itineraireRetour.getId(),
                        fixture.agenceFinale.getId(), fixture.agenceDepart.getId()));
        TransportArret nouveauDepart = nouveauTransport.getArrets().get(0);
        transportService.enregistrerPassageArret(nouveauDepart.getId());
        ColisTransport nouvelleParticipation = colisTransportService.creerParticipation(
                fixture.colis.getId(), nouveauTransport.getId(),
                nouveauTransport.getArrets().get(1).getId(), 2, null);
        OperationColis nouvelEmbarquement = avecStock
                ? operationColisService.embarquer(
                        nouvelleParticipation.getId(), nouveauDepart.getId(), 2,
                        emplacement.getId(), null, UUID.randomUUID().toString())
                : operationColisService.embarquer(
                        nouvelleParticipation.getId(), nouveauDepart.getId(), 2,
                        null, UUID.randomUUID().toString(),
                        fixture.agenceFinale.getId());

        return new TransferResult(
                ancienDechargement, nouvelEmbarquement, nouvelleParticipation, emplacement);
    }

    private void authentifier(String email) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(email, "test", List.of()));
    }

    private record TransferResult(
            OperationColis ancienDechargement,
            OperationColis nouvelEmbarquement,
            ColisTransport nouvelleParticipation,
            Emplacement emplacement) {
    }

    private record OperationPreparation(
            Transport transport,
            ColisTransport participation,
            TransportArret arretIntermediaire,
            TransportArret arrivee) {
    }

    private record ParticipationSetup(
            Long colisId,
            Long transportId,
            Long arretArriveeId,
            String email) {
    }

    private record Fixture(
            Utilisateur utilisateur,
            Bus bus,
            Itineraire itineraire,
            Agence agenceDepart,
            Agence agenceFinale,
            Agence agenceIntermediaire,
            Lieu lieuHorsPlan,
            Colis colis,
            LocalDateTime departPrevu,
            LocalDateTime arriveePrevue) {

        CreerTransportRequest demandeTransport() {
            return demandeTransport("TR-" + UUID.randomUUID());
        }

        CreerTransportRequest demandeTransport(String reference) {
            return demandeTransport(reference, "PLANIFIE");
        }

        CreerTransportRequest demandeTransport(String reference, String statut) {
            return new CreerTransportRequest(
                    reference, departPrevu, arriveePrevue, statut, null,
                    bus.getId(), itineraire.getId(), agenceDepart.getId(), agenceFinale.getId());
        }
    }
}
