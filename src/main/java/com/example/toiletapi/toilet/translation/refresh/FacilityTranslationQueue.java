package com.example.toiletapi.toilet.translation.refresh;

import static com.example.toiletapi.toilet.translation.ToiletTranslationModels.*;
import static com.example.toiletapi.toilet.translation.ToiletTranslationRepository.SOURCE_HASH_SQL;

import com.example.toiletapi.toilet.translation.ToiletTranslationRepository;
import com.example.toiletapi.toilet.translation.ToiletTranslationService;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

final class FacilityTranslationQueue {
    record Job(long id, String token, int attempts, String previousHash,
               boolean nameUnchanged, boolean addressUnchanged) {}
    record Source(Job job, Text korean, long visibilityVersion, FacilityAddressPlan plan) {
        Source(Job job, Text ko, long visibilityVersion) {
            this(job, ko, visibilityVersion, FacilityAddressPlan.of(ko.name(), ko.roadAddress(), ko.jibunAddress()));
        }
    }
    enum Outcome { DONE, REVIEW, RETRY, LIMIT, WAITING }
    static final class Superseded extends RuntimeException {}
    static final class LimitReached extends RuntimeException {}

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final ToiletTranslationRepository repository;
    private final ToiletTranslationService translations;
    private final FacilityTranslationSettings settings;
    private final TransactionTemplate independent;
    // UTC and Pacific months must agree for the character ledger to open. The
    // monthly baseline never changes the lifetime counter or replenishes a UTC day.
    private static final String CALL_WINDOW = """
            WHERE id=1 AND budget_day<=UTC_DATE()
              AND (budget_day<UTC_DATE() OR day_calls<LEAST(?,1200))
              AND EXISTS (
                  SELECT 1 FROM translation_month_control m
                   WHERE m.budget_month=DATE_FORMAT(UTC_DATE(),'%Y-%m')
                     AND m.approved_at<=UTC_TIMESTAMP(6)
                     AND m.call_limit BETWEEN 1 AND 15000
                     AND total_calls>=m.call_start
                     AND total_calls<m.call_start+LEAST(m.call_limit,?))
            """;
    private final FacilityTranslationReferences references;
    private final FacilityAddressReferences addresses;

    FacilityTranslationQueue(JdbcTemplate jdbc, TransactionTemplate tx, ToiletTranslationRepository repository,
                             ToiletTranslationService translations, FacilityTranslationSettings settings) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.repository = repository;
        this.translations = translations;
        this.settings = settings;
        this.independent = new TransactionTemplate(tx.getTransactionManager());
        independent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        independent.setTimeout(4);
        this.references = new FacilityTranslationReferences(jdbc, repository);
        this.addresses = new FacilityAddressReferences(jdbc, repository);
    }

    boolean ready(boolean external) {
        if (!external) return jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM facility_translation_queue
                               WHERE state='READY' AND due_at<=UTC_TIMESTAMP(6))
                """, Boolean.class);
        return jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM facility_translation_queue
                               WHERE state IN ('READY','WAITING') AND due_at<=UTC_TIMESTAMP(6))
                   AND EXISTS(SELECT 1 FROM facility_translation_usage
                """ + CALL_WINDOW + ")", Boolean.class, settings.dailyCalls(), settings.totalCalls());
    }

    boolean callsRemaining() {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM facility_translation_usage "
                + CALL_WINDOW + ")", Boolean.class, settings.dailyCalls(), settings.totalCalls()));
    }

    boolean installed() {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM information_schema.TRIGGERS
                 WHERE TRIGGER_SCHEMA=DATABASE() AND ACTION_TIMING='AFTER' AND (
                   (EVENT_OBJECT_TABLE='toilet_translation' AND TRIGGER_NAME IN
                     ('facility_refresh_ko_insert','facility_refresh_ko_update',
                      'cache_toilet_translation_insert','cache_toilet_translation_update'))
                   OR (EVENT_OBJECT_TABLE='toilet' AND TRIGGER_NAME='facility_refresh_visible'))
                """, Integer.class) == 5;
    }

    // Short claim transaction. A crash releases the job via the lease, a later edit replaces its token.
    Optional<Job> claim(boolean external) {
        return tx.execute(status -> {
            var job = jdbc.query("""
                    SELECT toilet_id,attempts,previous_hash,name_unchanged,address_unchanged
                      FROM facility_translation_queue
                     WHERE state IN ('READY',?) AND due_at<=UTC_TIMESTAMP(6)
                     ORDER BY is_backfill,due_at,toilet_id LIMIT 1 FOR UPDATE SKIP LOCKED
                    """, (rs,n) -> new Job(rs.getLong(1), UUID.randomUUID().toString(), rs.getInt(2),
                            rs.getString(3), rs.getBoolean(4), rs.getBoolean(5)), external ? "WAITING" : "READY")
                    .stream().findFirst();
            job.ifPresent(j -> jdbc.update("""
                    UPDATE facility_translation_queue SET token=?, due_at=UTC_TIMESTAMP(6)+INTERVAL 3 MINUTE
                     WHERE toilet_id=?
                    """, j.token(), j.id()));
            return job;
        });
    }

    Optional<Source> source(Job job) {
        var visibility = jdbc.query("""
                SELECT t.visibility_version FROM toilet t
                  JOIN facility_translation_queue q ON q.toilet_id=t.toilet_id
                 WHERE t.toilet_id=? AND t.visibility_status='VISIBLE' AND q.token=?
                """, (rs,n) -> rs.getLong(1), job.id(), job.token()).stream().findFirst();
        if (visibility.isEmpty()) return Optional.empty();
        Text ko = repository.find(job.id(), "ko", false).orElseThrow(Superseded::new);
        return Optional.of(new Source(job, ko, visibility.get(), FacilityRegionEvidence.plan(jdbc, ko, false)));
    }

    Optional<Text> current(Source source, String locale) {
        return repository.find(source.job().id(), locale, false);
    }

    // Check live canonical fields as well as the mirror. Never hold locks during an HTTP request.
    void verify(Source source, boolean lock) {
        var job = source.job();
        var found = jdbc.query("""
                SELECT t.name, t.road_address, t.jibun_address FROM toilet t
                  STRAIGHT_JOIN toilet_translation ko ON ko.toilet_id=t.toilet_id AND ko.locale='ko'
                  STRAIGHT_JOIN facility_translation_queue q ON q.toilet_id=t.toilet_id
                 WHERE t.toilet_id=? AND t.visibility_status='VISIBLE' AND t.visibility_version=?
                   AND ko.source_hash=? AND ko.version=? AND q.token=? AND ko.source_hash=(
                """ + SOURCE_HASH_SQL + ")" + (lock ? " FOR UPDATE" : ""), (rs,n) ->
                        Objects.equals(rs.getString(1), source.korean().name())
                        && Objects.equals(rs.getString(2), source.korean().roadAddress())
                        && Objects.equals(rs.getString(3), source.korean().jibunAddress()),
                job.id(), source.visibilityVersion(), source.korean().sourceHash(),
                source.korean().version(), job.token());
        if (found.isEmpty() || !found.getFirst()) throw new Superseded();
        if (FacilityRegionEvidence.required(source.korean())
                && !source.plan().equals(FacilityRegionEvidence.plan(jdbc, source.korean(), lock))) throw new Superseded();
    }

    boolean saveVerified(Source source, FacilityVerifiedParts parts) {
        return new FacilitySourceReview(this, jdbc, tx, repository, translations).apply(source, parts);
    }

    int recheckLocal() {
        return new FacilitySourceReview(this, jdbc, tx, repository, translations).recheck();
    }

    void reserve(Source source) {
        reserve(source, () -> true);
    }

    void reserve(Source source, java.util.function.BooleanSupplier reserveCharacters) {
        verify(source, false);
        // Commit before external I/O, even if the caller rolls its own transaction back.
        if (!Boolean.TRUE.equals(independent.execute(status -> jdbc.update("""
                UPDATE facility_translation_usage
                   SET day_calls=IF(budget_day=UTC_DATE(),day_calls+1,1),budget_day=UTC_DATE(),
                       total_calls=total_calls+1
                """ + CALL_WINDOW, settings.dailyCalls(), settings.totalCalls()) == 1))) throw new LimitReached();
        if (!reserveCharacters.getAsBoolean()) throw new LimitReached();
        // Either shared budget row might have been locked while visibility or the source changed.
        verify(source, false);
    }

    void save(Source source, TranslationInput result, Optional<Text> previous, Text pivot) {
        save(source, result, previous, pivot, false);
    }

    boolean reuse(Source source, String locale, Optional<Text> previous, Text pivot) {
        if (source.plan().blocked() || source.plan().detailReview() || source.plan().requiresAliasEvidence()) return false;
        return tx.execute(status -> {
            var match = references.match(source.korean(), locale, pivot);
            if (match.isEmpty()) return false;
            var input = match.get();
            if (!Objects.equals(input.name(), FacilityPlaceNames.name(source.korean(), locale, input.name()))
                    || !Objects.equals(input.roadAddress(), FacilityPlaceNames.normalize(source.korean(), locale, input.roadAddress(), true))
                    || !Objects.equals(input.jibunAddress(), FacilityPlaceNames.normalize(source.korean(), locale, input.jibunAddress(), false)))
                return false;
            // The reference and the destination stay locked through the cache event and commit.
            save(source, match.get(), previous, pivot);
            return true;
        });
    }

    boolean acceptsAlias(Source source, Text tw, boolean lock) {
        long id = source.job().id();
        return FacilityHongKongAlias.accepts(source.korean(), tw,
                repository.find(id, "en", lock).orElse(null), repository.find(id, "zh-cn", lock).orElse(null));
    }

    boolean reuseRoad(Source source, Text previous) {
        if (!source.plan().requiresConfirmation() || !missingAddress(previous) || !"en".equals(previous.locale()))
            return false;
        return reuseRoad(source, Optional.of(previous), previous.name(), previous.source());
    }

    boolean reuseRoad(Source source, Optional<Text> previous, String name, String method) {
        if (!source.plan().requiresConfirmation() || source.plan().detailReview()
                || source.plan().requiresAliasEvidence()) return false;
        return tx.execute(status -> {
            var road = addresses.match(source.korean(), source.plan().road());
            if (road.isEmpty()) return false;
            save(source, new TranslationInput(source.job().id(), "en", name, road.get(), null,
                    source.korean().sourceHash(), method, "MOIS_JUSO_ORIGINAL"), previous, null);
            return true;
        });
    }

    void save(Source source, TranslationInput result, Optional<Text> previous, Text pivot, boolean fresh) {
        if (result.toiletId() != source.job().id() || !source.korean().sourceHash().equals(result.expectedSourceHash()))
            throw new Superseded();
        tx.executeWithoutResult(status -> {
            verify(source, true);
            long id = source.job().id();
            if (pivot != null && !repository.find(id, pivot.locale(), true).equals(Optional.of(pivot)))
                throw new Superseded();
            if ("zh-hk".equals(result.locale()) && FacilityTranslationRefresh.latinAlias(result.name())
                    && (pivot == null || !result.name().equals(pivot.name()) || !acceptsAlias(source, pivot, true)))
                throw new Superseded();
            if (previous.filter(row -> row.manualOverride() || row.reviewedAt() != null || (row.current()
                    && !addressFillOnly(row, result, pivot))).isPresent()
                    || !repository.find(id, result.locale(), true).equals(previous)) throw new Superseded();
            if (!translations.saveMachineTranslation(result)) throw new Superseded();
            if (fresh) references.remember(result, pivot);
        });
    }

    static final String REJECTED_ADDRESS = "NMT_ADDRESS_NUMBER_MISMATCH";

    // Only our own name-only machine rows are eligible, never an existing address or a reviewed name.
    static boolean missingAddress(Text row) {
        if (!row.current() || row.manualOverride() || row.reviewedAt() != null
                || !"MACHINE_TRANSLATED".equals(row.status()) || !"NO_RESULT".equals(row.addressStatus())
                || row.name() == null || row.name().isBlank()
                || row.roadAddress() != null || row.jibunAddress() != null) return false;
        return switch (row.locale()) {
            case "en" -> "GOOGLE_NMT_KO".equals(row.source()) && "MOIS_JUSO_NO_RESULT".equals(row.addressSource());
            case "ja", "zh-cn" -> "GOOGLE_NMT_EN_PIVOT".equals(row.source())
                    && ("UNAVAILABLE".equals(row.addressSource()) || REJECTED_ADDRESS.equals(row.addressSource()));
            case "zh-tw" -> "GOOGLE_NMT_KO".equals(row.source()) && REJECTED_ADDRESS.equals(row.addressSource());
            default -> false;
        };
    }

    static boolean officialPivot(Text en) {
        return en != null && en.current() && !en.manualOverride() && en.reviewedAt() == null && "en".equals(en.locale())
                && "TRANSLATED".equals(en.addressStatus()) && "MOIS_JUSO_ORIGINAL".equals(en.addressSource())
                && (en.roadAddress() != null || en.jibunAddress() != null);
    }

    private static boolean addressFillOnly(Text row, TranslationInput input, Text pivot) {
        if (!missingAddress(row) || !row.name().equals(input.name()) || !row.source().equals(input.source())
                || !row.sourceHash().equals(input.expectedSourceHash())
                || (input.roadAddress() == null && input.jibunAddress() == null)) return false;
        return switch (row.locale()) {
            case "en" -> pivot == null && "MOIS_JUSO_ORIGINAL".equals(input.addressSource());
            case "zh-tw" -> pivot == null && "GOOGLE_NMT_KO".equals(input.addressSource());
            case "ja", "zh-cn" -> officialPivot(pivot) && "GOOGLE_NMT_EN_PIVOT".equals(input.addressSource());
            default -> false;
        };
    }

    // Reconcile only current machine translations. One short transaction
    // per facility, with the same source lock and cache events as ordinary translation.
    int correctPlaceNames() {
        var ids = jdbc.queryForList("""
                SELECT toilet_id FROM toilet WHERE visibility_status='VISIBLE'
                   AND (road_address LIKE '%신안군 지도읍 %' OR jibun_address LIKE '%신안군 지도읍 %')
                """, Long.class);
        int changed = 0;
        for (long id : ids) changed += tx.execute(status -> correctPlaceNames(id));
        return changed;
    }

    private int correctPlaceNames(long id) {
        var locked = jdbc.queryForList("""
                SELECT t.toilet_id FROM toilet t
                  STRAIGHT_JOIN toilet_translation ko ON ko.toilet_id=t.toilet_id AND ko.locale='ko'
                 WHERE t.toilet_id=? AND t.visibility_status='VISIBLE' AND NOT ko.manual_override
                   AND ko.reviewed_at IS NULL AND BINARY t.name=BINARY ko.name
                   AND BINARY t.road_address <=> BINARY ko.road_address
                   AND BINARY t.jibun_address <=> BINARY ko.jibun_address
                   AND ko.source_hash=(
                """ + SOURCE_HASH_SQL + ") FOR UPDATE", Long.class, id);
        if (locked.isEmpty()) return 0;
        Text ko = repository.find(id, "ko", true).orElseThrow();
        int changed = 0;
        for (String locale : java.util.List.of("ja", "zh-cn", "zh-tw", "zh-hk")) {
            String method = switch (locale) {
                case "zh-tw" -> "GOOGLE_NMT_KO";
                case "zh-hk" -> "LOCAL_HK_FROM_TW_V1";
                default -> "GOOGLE_NMT_EN_PIVOT";
            };
            var row = repository.find(id, locale, true).orElse(null);
            if (row == null || !row.current() || row.manualOverride() || row.reviewedAt() != null
                    || !"MACHINE_TRANSLATED".equals(row.status()) || !"TRANSLATED".equals(row.addressStatus())
                    || !method.equals(row.source()) || !method.equals(row.addressSource())
                    || row.name() == null || row.name().isBlank() || !row.name().equals(row.name().strip())) continue;
            String name = FacilityPlaceNames.name(ko, locale, row.name());
            String road = FacilityPlaceNames.normalize(ko, locale, row.roadAddress(), true);
            String lot = FacilityPlaceNames.normalize(ko, locale, row.jibunAddress(), false);
            if ((name.equals(row.name()) && Objects.equals(road, row.roadAddress()) && Objects.equals(lot, row.jibunAddress()))
                    || (row.roadAddress() != null && !FacilityTranslationRefresh.acceptable(row.roadAddress(), road, 500))
                    || (row.jibunAddress() != null && !FacilityTranslationRefresh.acceptable(row.jibunAddress(), lot, 500)))
                continue;
            if (translations.saveMachineTranslation(new TranslationInput(id, locale, name, road, lot,
                    ko.sourceHash(), row.source(), row.addressSource()))) changed++;
        }
        return changed;
    }

    // Only old backfills used the generic REVIEW code. A later decision, even
    // an unclassified one, never re-enters this rule on a worker restart.
    int recoverAddresses() {
        var candidates = jdbc.query("""
                SELECT toilet_id, token, attempts FROM facility_translation_queue
                 WHERE state='REVIEW' AND last_error='REVIEW' AND is_backfill=TRUE
                   AND previous_hash IS NULL AND NOT name_unchanged AND NOT address_unchanged
                   AND attempts BETWEEN 1 AND 2 ORDER BY toilet_id
                """, (rs,n) -> new Job(rs.getLong(1), rs.getString(2), rs.getInt(3), null, false, false));
        int recovered = 0;
        for (Job job : candidates) {
            try {
                var target = source(job).orElse(null);
                if (target == null || !FacilityTranslationProvider.supportsRecovery(
                        target.korean().roadAddress(), target.korean().jibunAddress())) continue;
                recovered += tx.execute(status -> recoverAddress(target));
            } catch (Superseded stale) {
                // The source changed. The normal trigger owns the replacement job.
            }
        }
        return recovered;
    }

    private int recoverAddress(Source source) {
        verify(source, true);
        Job job = source.job();
        for (String locale : java.util.List.of("en", "ja", "zh-cn", "zh-tw", "zh-hk")) {
            Text row = repository.find(job.id(), locale, true).orElse(null);
            if (row == null || !row.current() || row.manualOverride() || row.reviewedAt() != null
                    || !row.sourceHash().equals(source.korean().sourceHash())
                    || !"MACHINE_TRANSLATED".equals(row.status()) || row.name() == null || row.name().isBlank())
                return 0;
            if (locale.equals("zh-tw") || locale.equals("zh-hk")) {
                if (!"TRANSLATED".equals(row.addressStatus())
                        || (row.roadAddress() == null && row.jibunAddress() == null)) return 0;
            } else if (!missingAddress(row) || REJECTED_ADDRESS.equals(row.addressSource())) return 0;
        }
        return jdbc.update("""
                UPDATE facility_translation_queue
                   SET state='WAITING', token=?, last_error='AUTO_ADDR_V2', due_at=UTC_TIMESTAMP(6)
                 WHERE toilet_id=? AND token=? AND state='REVIEW' AND last_error='REVIEW'
                   AND is_backfill=TRUE AND previous_hash IS NULL AND NOT name_unchanged
                   AND NOT address_unchanged AND attempts=?
                """, UUID.randomUUID().toString(), job.id(), job.token(), job.attempts());
    }

    void finish(Job job, Outcome outcome) {
        finish(job, outcome, null);
    }

    void finish(Job job, Outcome outcome, String detailCode) {
        if (outcome == Outcome.DONE) {
            jdbc.update("DELETE FROM facility_translation_queue WHERE toilet_id=? AND token=?",
                    job.id(), job.token());
            return;
        }
        if (outcome == Outcome.LIMIT) {
            jdbc.update("""
                    UPDATE facility_translation_queue SET due_at=UTC_DATE()+INTERVAL 1 DAY,last_error='LIMIT'
                     WHERE toilet_id=? AND token=?
                    """, job.id(), job.token());
            return;
        }
        if (outcome == Outcome.WAITING) {
            jdbc.update("""
                    UPDATE facility_translation_queue SET state=?,last_error=NULL,due_at=UTC_TIMESTAMP(6)
                     WHERE toilet_id=? AND token=?
                    """, outcome.name(), job.id(), job.token());
            return;
        }
        String reason = outcome.name();
        if (outcome == Outcome.REVIEW) {
            reason = detailCode != null && detailCode.matches("[A-Z]+_[A-Z_]{1,25}")
                    && detailCode.length() <= 32 ? detailCode : "REVIEW_UNKNOWN";
            // Official data may lag a new facility. Give a zero-result lookup
            // exactly one later opportunity, never an ambiguous/unsafe match.
            if (job.attempts() == 0 && reason.equals("EN_ADDR_EMPTY")) {
                jdbc.update("""
                        UPDATE facility_translation_queue SET state='WAITING', attempts=attempts+1,
                               due_at=UTC_TIMESTAMP(6)+INTERVAL 7 DAY, last_error=?
                         WHERE toilet_id=? AND token=? AND attempts=0
                        """, reason, job.id(), job.token());
                return;
            }
        }
        boolean stop = outcome == Outcome.REVIEW || job.attempts() >= 4;
        int delay = switch (job.attempts()) { case 0 -> 60; case 1 -> 300; case 2 -> 1800; default -> 7200; };
        jdbc.update("""
                UPDATE facility_translation_queue SET state=?, attempts=attempts+1,
                       due_at=TIMESTAMPADD(SECOND,?,UTC_TIMESTAMP(6)), last_error=?
                 WHERE toilet_id=? AND token=?
                """, stop ? "REVIEW" : "READY", delay, reason, job.id(), job.token());
    }
}
