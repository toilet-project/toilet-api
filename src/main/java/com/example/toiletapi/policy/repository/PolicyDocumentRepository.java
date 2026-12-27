package com.example.toiletapi.policy.repository;

import com.example.toiletapi.policy.model.PolicyDocument;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PolicyDocumentRepository extends JpaRepository<PolicyDocument, Long> {
    List<PolicyDocument> findAllByActiveTrueOrderByRequiredDescPolicyKeyAsc();

    @Query(value = "SELECT COUNT(*) FROM growth_policy_snapshot WHERE policy_version = :version", nativeQuery = true)
    long countGrowthSnapshots(@Param("version") String version);
}
