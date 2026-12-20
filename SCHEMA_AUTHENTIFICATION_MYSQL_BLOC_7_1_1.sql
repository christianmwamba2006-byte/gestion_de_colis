-- Socle Utilisateur / Role / Affectation et dependances structurelles.
-- Ce script est prepare uniquement : ne pas l'executer sans autorisation.
-- Il ne cree ni base de donnees ni tables d'autres domaines; seuls les roles de reference sont inseres.
-- Precondition d'execution : la base MySQL gestion_colis doit deja exister.
-- Le defaut de collation de la base est un choix separe : voir
-- CONFIGURER_COLLATION_DEFAUT_GESTION_COLIS_MYSQL.sql.
-- Les tables de ce script declarent chacune explicitement leur collation.

SET NAMES utf8mb4;
USE gestion_colis;

CREATE TABLE lieu (
    id_lieu BIGINT NOT NULL AUTO_INCREMENT,
    nom_lieu VARCHAR(100) NOT NULL,
    type_lieu VARCHAR(50) NOT NULL,
    description TEXT NULL,
    CONSTRAINT pk_lieu PRIMARY KEY (id_lieu)
) ENGINE=InnoDB DEFAULT CHARACTER SET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE utilisateur (
    id_utilisateur BIGINT NOT NULL AUTO_INCREMENT,
    nom VARCHAR(50) NOT NULL,
    postnom VARCHAR(50) NOT NULL,
    prenom VARCHAR(50) NOT NULL,
    telephone VARCHAR(20) NOT NULL,
    email VARCHAR(100) NOT NULL,
    mot_de_passe VARCHAR(255) NOT NULL,
    statut VARCHAR(50) NOT NULL,
    date_creation DATETIME(6) NOT NULL,
    CONSTRAINT pk_utilisateur PRIMARY KEY (id_utilisateur),
    CONSTRAINT uk_utilisateur_email UNIQUE (email)
) ENGINE=InnoDB DEFAULT CHARACTER SET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE role (
    id_role BIGINT NOT NULL AUTO_INCREMENT,
    code VARCHAR(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NOT NULL,
    libelle VARCHAR(50) NOT NULL,
    description TEXT NULL,
    CONSTRAINT pk_role PRIMARY KEY (id_role),
    CONSTRAINT uk_role_code UNIQUE (code)
) ENGINE=InnoDB DEFAULT CHARACTER SET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

INSERT INTO role (code, libelle, description) VALUES
    ('ADMINISTRATEUR', 'Administrateur', 'Administration globale'),
    ('AGENT_ENREGISTREMENT', 'Agent d’enregistrement', NULL),
    ('AGENT_STOCK', 'Agent de stock', NULL),
    ('RESPONSABLE_AGENCE', 'Responsable d’agence', NULL);

CREATE TABLE agence (
    id_agence BIGINT NOT NULL AUTO_INCREMENT,
    nom_agence VARCHAR(100) NOT NULL,
    adresse VARCHAR(255) NOT NULL,
    telephone VARCHAR(20) NOT NULL,
    statut VARCHAR(50) NOT NULL,
    id_lieu BIGINT NOT NULL,
    CONSTRAINT pk_agence PRIMARY KEY (id_agence),
    CONSTRAINT fk_agence_lieu
        FOREIGN KEY (id_lieu) REFERENCES lieu (id_lieu)
) ENGINE=InnoDB DEFAULT CHARACTER SET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE affectation (
    id_affectation BIGINT NOT NULL AUTO_INCREMENT,
    date_debut DATETIME(6) NOT NULL,
    date_fin DATETIME(6) NULL,
    statut VARCHAR(50) NOT NULL,
    id_utilisateur BIGINT NOT NULL,
    id_role BIGINT NOT NULL,
    id_agence BIGINT NULL,
    CONSTRAINT pk_affectation PRIMARY KEY (id_affectation),
    CONSTRAINT fk_affectation_utilisateur
        FOREIGN KEY (id_utilisateur) REFERENCES utilisateur (id_utilisateur),
    CONSTRAINT fk_affectation_role
        FOREIGN KEY (id_role) REFERENCES role (id_role),
    CONSTRAINT fk_affectation_agence
        FOREIGN KEY (id_agence) REFERENCES agence (id_agence)
) ENGINE=InnoDB DEFAULT CHARACTER SET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
