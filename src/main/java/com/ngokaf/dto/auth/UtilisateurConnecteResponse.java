package com.ngokaf.dto.auth;

import com.ngokaf.entity.Utilisateur;

public record UtilisateurConnecteResponse(
        Long id,
        String nom,
        String postnom,
        String prenom,
        String email,
        String statut) {

    public static UtilisateurConnecteResponse depuis(Utilisateur utilisateur) {
        return new UtilisateurConnecteResponse(
                utilisateur.getId(),
                utilisateur.getNom(),
                utilisateur.getPostnom(),
                utilisateur.getPrenom(),
                utilisateur.getEmail(),
                utilisateur.getStatut());
    }
}
