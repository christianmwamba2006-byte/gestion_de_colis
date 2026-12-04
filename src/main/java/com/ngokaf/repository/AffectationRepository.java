package com.ngokaf.repository;

import com.ngokaf.entity.Affectation;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;

public interface AffectationRepository extends JpaRepository<Affectation, Long> {

    List<Affectation> findByUtilisateur_Id(Long utilisateurId);

    List<Affectation> findByUtilisateur_IdAndStatut(Long utilisateurId, String statut);

    List<Affectation> findByAgence_Id(Long agenceId);

    List<Affectation> findByRole_Id(Long roleId);

    @Query("select a from Affectation a "
            + "where a.utilisateur.id = :utilisateurId "
            + "and a.statut = :statut "
            + "and a.dateDebut <= :instant "
            + "and (a.dateFin is null or :instant < a.dateFin)")
    List<Affectation> findValidesA(
            @Param("utilisateurId") Long utilisateurId,
            @Param("statut") String statut,
            @Param("instant") LocalDateTime instant);
}
