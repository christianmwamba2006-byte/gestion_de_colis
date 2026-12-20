-- Instruction autonome : ne pas l'inclure dans la migration metier Phase 1.
-- Elle ne convertit pas les tables ni les colonnes existantes; elle ne fixe que
-- les valeurs par defaut utilisees lors de futures creations sans collation explicite.
--
-- Base neuve : apres la creation de la base gestion_colis et avant le script
-- de preparation du schema ou tout autre CREATE TABLE.
-- Base existante : apres un audit en lecture seule des collations des tables,
-- et apres validation reussie de la migration metier sur MySQL 8 isole; executer
-- cette instruction separement, avec autorisation explicite, avant les prochains
-- scripts qui creent des tables. Ne pas la traiter comme une migration automatique.
-- Les tables existantes restent a convertir/verifier par leur propre DDL controle.

ALTER DATABASE gestion_colis
    DEFAULT CHARACTER SET utf8mb4
    COLLATE utf8mb4_0900_ai_ci;
