package com.ngokaf.repository;

import com.ngokaf.entity.RemiseColis;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Transactional(readOnly = true)
public interface RemiseColisRepository extends Repository<RemiseColis, Long> {

    Optional<RemiseColis> findById(Long id);

    Optional<RemiseColis> findByCleIdempotence(String cleIdempotence);

    @Transactional
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from RemiseColis r where r.colis.id = :colisId "
            + "order by r.id")
    List<RemiseColis> findByColisIdForUpdate(@Param("colisId") Long colisId);

    @Transactional
    RemiseColis save(RemiseColis remise);
}
