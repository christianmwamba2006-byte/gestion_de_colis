package com.ngokaf.service;

import com.ngokaf.entity.Agence;
import com.ngokaf.entity.Affectation;
import com.ngokaf.entity.Colis;
import com.ngokaf.entity.Contact;
import com.ngokaf.entity.Etiquette;
import com.ngokaf.entity.Expedition;
import com.ngokaf.entity.FormatEtiquette;
import com.ngokaf.entity.Lieu;
import com.ngokaf.entity.Role;
import com.ngokaf.entity.StatutEtiquette;
import com.ngokaf.entity.TypeColis;
import com.ngokaf.entity.Utilisateur;
import com.ngokaf.repository.EtiquetteRepository;
import com.ngokaf.repository.RoleRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.PersistenceException;
import jakarta.validation.Validator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class EtiquetteServiceTest {

    @PersistenceContext
    private EntityManager entityManager;

    @Autowired
    private EtiquetteService etiquetteService;

    @Autowired
    private EtiquetteRepository etiquetteRepository;

    @Autowired
    private RoleRepository roleRepository;

    @Autowired
    private Validator validator;

    @AfterEach
    void nettoyerContexteAuthentification() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void remplaceUneEtiquetteEnConservantLHistoriqueEtUneSeuleActive() {
        Fixture fixture = creerFixture();

        Etiquette premiere = etiquetteService.creerOuRemplacer(
                fixture.colisId(), fixture.formatParDefautId());
        entityManager.flush();

        Etiquette seconde = etiquetteService.creerOuRemplacer(
                fixture.colisId(), fixture.autreFormatId());
        entityManager.flush();

        assertThat(premiere.getStatut()).isEqualTo(StatutEtiquette.REMPLACEE);
        assertThat(seconde.getStatut()).isEqualTo(StatutEtiquette.ACTIVE);
        assertThat(seconde.getDateGeneration()).isNotNull();
        assertThat(seconde.getReferenceQr()).isNotBlank().isNotEqualTo(premiere.getReferenceQr());
        assertThat(etiquetteRepository.findAllByColis_Id(fixture.colisId())).hasSize(2);
        assertThat(etiquetteRepository.findAllByColis_IdAndStatut(
                fixture.colisId(), StatutEtiquette.ACTIVE)).hasSize(1);
    }

    @Test
    void autoriseUnAgentEnregistrementDansSonAgence() {
        Fixture fixture = creerFixture();

        Etiquette etiquette = etiquetteService.creerOuRemplacer(
                fixture.colisId(), fixture.formatParDefautId());

        assertThat(etiquette.getStatut()).isEqualTo(StatutEtiquette.ACTIVE);
        assertThat(etiquette.getColis().getExpedition().getAgenceOrigine().getId())
                .isEqualTo(fixture.agenceId());
    }

    @Test
    void refuseUnAgentEnregistrementDansUneAutreAgence() {
        Fixture fixture = creerFixture("AGENT_ENREGISTREMENT", true);

        assertThatThrownBy(() -> etiquetteService.creerOuRemplacer(
                fixture.colisId(), fixture.formatParDefautId()))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(etiquetteRepository.findAllByColis_Id(fixture.colisId())).isEmpty();
    }

    @Test
    void refuseUnAgentStock() {
        Fixture fixture = creerFixture("AGENT_STOCK", false);

        assertThatThrownBy(() -> etiquetteService.creerOuRemplacer(
                fixture.colisId(), fixture.formatParDefautId()))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(etiquetteRepository.findAllByColis_Id(fixture.colisId())).isEmpty();
    }

    @Test
    void refuseUnResponsableAgence() {
        Fixture fixture = creerFixture("RESPONSABLE_AGENCE", false);

        assertThatThrownBy(() -> etiquetteService.creerOuRemplacer(
                fixture.colisId(), fixture.formatParDefautId()))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(etiquetteRepository.findAllByColis_Id(fixture.colisId())).isEmpty();
    }

    @Test
    void autoriseUnAdministrateurGlobalDansUneAgenceActive() {
        Fixture fixture = creerFixture("ADMINISTRATEUR", false);

        Etiquette etiquette = etiquetteService.creerOuRemplacer(
                fixture.colisId(), fixture.formatParDefautId());

        assertThat(etiquette.getStatut()).isEqualTo(StatutEtiquette.ACTIVE);
        assertThat(etiquette.getColis().getExpedition().getAgenceOrigine().getId())
                .isEqualTo(fixture.agenceId());
    }

    @Test
    void refuseUnUtilisateurNonAuthentifie() {
        Fixture fixture = creerFixture();
        SecurityContextHolder.clearContext();

        assertThatThrownBy(() -> etiquetteService.creerOuRemplacer(
                fixture.colisId(), fixture.formatParDefautId()))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(etiquetteRepository.findAllByColis_Id(fixture.colisId())).isEmpty();
    }

    @Test
    void refuseLaCreationDansUneAgenceInactive() {
        Fixture fixture = creerFixture();
        entityManager.find(Agence.class, fixture.agenceId()).setStatut("INACTIVE");

        assertThatThrownBy(() -> etiquetteService.creerOuRemplacer(
                fixture.colisId(), fixture.formatParDefautId()))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(etiquetteRepository.findAllByColis_Id(fixture.colisId())).isEmpty();
    }

    @Test
    void refuseLeRemplacementDansUneAgenceInactiveSansModifierLHistorique() {
        Fixture fixture = creerFixture();
        Etiquette premiere = etiquetteService.creerOuRemplacer(
                fixture.colisId(), fixture.formatParDefautId());
        entityManager.flush();
        entityManager.find(Agence.class, fixture.agenceId()).setStatut("INACTIVE");

        assertThatThrownBy(() -> etiquetteService.creerOuRemplacer(
                fixture.colisId(), fixture.autreFormatId()))
                .isInstanceOf(AccessDeniedException.class);

        assertThat(premiere.getStatut()).isEqualTo(StatutEtiquette.ACTIVE);
        assertThat(etiquetteRepository.findAllByColis_Id(fixture.colisId())).hasSize(1);
        assertThat(etiquetteRepository.findAllByColis_IdAndStatut(
                fixture.colisId(), StatutEtiquette.ACTIVE)).containsExactly(premiere);
    }

    @Test
    void laReferenceQrEstUnique() {
        Fixture fixture = creerFixture();
        Etiquette premiere = etiquetteService.creerOuRemplacer(
                fixture.colisId(), fixture.formatParDefautId());
        entityManager.flush();

        Etiquette doublon = new Etiquette(
                premiere.getReferenceQr(),
                entityManager.getReference(Colis.class, fixture.colisId()),
                entityManager.getReference(FormatEtiquette.class, fixture.formatParDefautId()),
                LocalDateTime.now());

        assertThatThrownBy(() -> {
            entityManager.persist(doublon);
            entityManager.flush();
        }).isInstanceOf(PersistenceException.class);
    }

    @Test
    void lesRelationsObligatoiresSontValideesEtEstActiveEstAbsent() {
        Etiquette etiquette = new Etiquette("qr-test", null, null, LocalDateTime.now());

        assertThat(validator.validate(etiquette))
                .extracting(violation -> violation.getPropertyPath().toString())
                .contains("colis", "format");
        assertThat(Etiquette.class.getDeclaredFields())
                .noneMatch(field -> field.getName().equals("estActive"));
    }

    @Test
    void lesStatutsSontLimitesAuxValeursRetenues() {
        assertThat(StatutEtiquette.values()).containsExactly(
                StatutEtiquette.ACTIVE,
                StatutEtiquette.REMPLACEE,
                StatutEtiquette.DESACTIVEE);
    }

    private Fixture creerFixture() {
        return creerFixture("AGENT_ENREGISTREMENT", false);
    }

    private Fixture creerFixture(String codeRole, boolean affectationDansAutreAgence) {
        String suffixe = UUID.randomUUID().toString();

        Lieu lieu = new Lieu("Lieu-" + suffixe, "VILLE", null);
        entityManager.persist(lieu);

        Contact contact = new Contact("Nom", "Postnom", "0990000000", "Adresse", lieu);
        entityManager.persist(contact);

        Agence agence = new Agence("Agence-" + suffixe, "Adresse", "0990000001", "ACTIVE", lieu);
        entityManager.persist(agence);

        Utilisateur utilisateur = new Utilisateur(
                "Nom", "Postnom", "Prenom", "0990000002",
                suffixe + "@example.test", "hash-test", "ACTIF", LocalDateTime.now());
        entityManager.persist(utilisateur);

        Agence agenceAffectation = agence;
        if (affectationDansAutreAgence) {
            Lieu autreLieu = new Lieu("Autre-lieu-" + suffixe, "VILLE", null);
            entityManager.persist(autreLieu);
            agenceAffectation = new Agence(
                    "Autre-agence-" + suffixe, "Adresse", "0990000003", "ACTIVE", autreLieu);
            entityManager.persist(agenceAffectation);
        }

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
                "ADMINISTRATEUR".equals(codeRole) ? null : agenceAffectation));

        Expedition expedition = new Expedition(
                BigDecimal.ZERO, null, contact, agence, utilisateur, LocalDateTime.now());
        entityManager.persist(expedition);

        FormatEtiquette formatParDefaut = new FormatEtiquette(
                "A6-" + suffixe, new BigDecimal("10.00"), new BigDecimal("15.00"),
                "THERMIQUE", null);
        entityManager.persist(formatParDefaut);

        FormatEtiquette autreFormat = new FormatEtiquette(
                "A5-" + suffixe, new BigDecimal("15.00"), new BigDecimal("21.00"),
                "THERMIQUE", null);
        entityManager.persist(autreFormat);

        TypeColis typeColis = new TypeColis("Carton-" + suffixe, null, "ACTIVE", formatParDefaut);
        entityManager.persist(typeColis);

        Colis colis = new Colis(
                "COLIS-" + suffixe, "Carton", 1, null, "ENREGISTRE",
                LocalDateTime.now(), null, typeColis, expedition, lieu, contact, null);
        entityManager.persist(colis);
        entityManager.flush();

        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        utilisateur.getEmail(), "test", List.of()));
        return new Fixture(
                colis.getId(), formatParDefaut.getId(), autreFormat.getId(),
                agence.getId());
    }

    private record Fixture(
            Long colisId,
            Long formatParDefautId,
            Long autreFormatId,
            Long agenceId) {
    }
}
