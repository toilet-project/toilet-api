package com.example.toiletapi.toilet.translation.refresh;

import static com.example.toiletapi.toilet.translation.ToiletTranslationModels.*;
import static com.example.toiletapi.toilet.translation.refresh.FacilityTranslationQueue.*;

import com.example.toiletapi.toilet.translation.TranslationCharacterBudget;
import com.example.toiletapi.toilet.translation.refresh.FacilityTranslationProvider.AddressIssue;
import com.example.toiletapi.toilet.translation.refresh.FacilityTranslationProvider.AddressLookup;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Each saved locale is a checkpoint. English supplies Japanese and Simplified Chinese only. */
final class FacilityTranslationRefresh {
    private static final Logger log = LoggerFactory.getLogger(FacilityTranslationRefresh.class);
    private static final Pattern INVALID = Pattern.compile("[\\p{IsHangul}\\p{Cc}<>]");
    private static final Pattern NUMBER = Pattern.compile("[0-9]+(?:-[0-9]+)*");
    private static final Pattern HAN = Pattern.compile("\\p{IsHan}");
    private static final Pattern JAPANESE = Pattern.compile("[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}]");
    private static final String HONG_KONG_SOURCE = "LOCAL_HK_FROM_TW_V1";
    private static final List<String> LOCALES = List.of("en", "ja", "zh-cn", "zh-tw", "zh-hk");
    private final FacilityTranslationQueue queue;
    private final FacilityTranslationProvider provider;
    private final TranslationCharacterBudget budget;

    FacilityTranslationRefresh(FacilityTranslationQueue queue, FacilityTranslationProvider provider,
                               TranslationCharacterBudget budget) {
        this.queue = queue;
        this.provider = provider;
        this.budget = budget;
    }

    // Local to one claim. A missing dependent language must not hide the original failure.
    private static final class Review {
        private String first;
        void record(String code) {
            // Empty official results alone allow one recheck. An independent defect must stop it,
            // even if the English lookup happened first. Missing pivot addresses are consequences.
            if (first == null || ("EN_ADDR_EMPTY".equals(first) && !code.equals("EN_ADDR_UNKNOWN")
                    && !code.equals("JA_ADDR_EMPTY") && !code.equals("CN_ADDR_EMPTY"))) first = code;
        }
        void record(String locale, String field, Issue issue) {
            String language = switch (locale) {
                case "en" -> "EN";
                case "ja" -> "JA";
                case "zh-cn" -> "CN";
                case "zh-tw" -> "TW";
                case "zh-hk" -> "HK";
                default -> throw new IllegalArgumentException("Unsupported locale");
            };
            record(language + "_" + field + "_" + issue.name());
            log.info("Facility translation review: locale={} field={} reason={}", locale, field, issue);
        }
    }

    Optional<Outcome> runOne(boolean external) {
        boolean allowCalls = external && provider != null;
        return queue.claim(allowCalls).map(job -> {
            Outcome result;
            var review = new Review();
            try {
                result = queue.source(job).map(source -> refresh(source, allowCalls, review)).orElse(Outcome.DONE);
            } catch (LimitReached limit) {
                result = Outcome.LIMIT;
            } catch (RuntimeException failed) {
                // Includes a changed source or a failed save. The token fences newer events.
                result = Outcome.RETRY;
            }
            if (result == Outcome.REVIEW) queue.finish(job, result, review.first);
            else queue.finish(job, result);
            return result;
        });
    }

    private Outcome refresh(Source source, boolean allowCalls, Review review) {
        if (!present(source.korean().name())) {
            review.record("KO_NAME_EMPTY");
            return Outcome.REVIEW;
        }
        boolean retry = false;
        boolean rejectedText = false;
        boolean waiting = false;
        for (String locale : LOCALES) {
            Optional<Text> previous = queue.current(source, locale);
            boolean fill = previous.filter(FacilityTranslationQueue::missingAddress).isPresent();
            if (previous.isPresent()) {
                Text row = previous.get();
                // A reviewed translation is never overwritten, even when its source is outdated.
                if (row.manualOverride() || (row.current() && !fill)) {
                    if (!row.current() || !present(row.name()) || !hasAddress(row)) {
                        if (row.manualOverride() || row.reviewedAt() != null) review.record("MANUAL_CONFLICT");
                        else review.record(locale, !present(row.name()) ? "NAME" : "ADDR", Issue.EMPTY);
                    }
                    continue;
                }
            }
            // Never reuse data from an older edit when several changes have been coalesced.
            Text reusable = previous.filter(row -> fill || row.sourceHash().equals(source.job().previousHash()))
                    .orElse(null);
            // Never dispatch zh-HK to a separately billed model or copy another facility's derived row.
            if (locale.equals("zh-hk")) {
                Text tw = queue.current(source, "zh-tw").orElse(null);
                Optional<TranslationInput> hk = hongKong(source, tw, reusable, review);
                if (hk.isPresent()) queue.save(source, hk.get(), previous, tw);
                continue;
            }
            Text pivot = null;
            if (locale.equals("ja") || locale.equals("zh-cn")) {
                pivot = queue.current(source, "en")
                        .filter(en -> en.current() && present(en.name())
                                && en.sourceHash().equals(source.korean().sourceHash())).orElse(null);
                if (pivot == null) {
                    if (allowCalls) review.record("EN_NAME_EMPTY");
                    else waiting = true;
                    continue;
                }
            }
            if (fill && pivot != null && (!officialPivot(pivot)
                    || present(pivot.roadAddress()) == present(pivot.jibunAddress()))) {
                review.record(pivot.manualOverride() ? "MANUAL_CONFLICT" : "EN_ADDR_UNKNOWN");
                continue;
            }
            if (!fill && queue.reuse(source, locale, previous, pivot)) continue;
            if (!allowCalls) {
                waiting = true;
                continue;
            }
            boolean keepName = fill || keepName(source.job(), reusable);
            TranslationInput result;
            try {
                result = locale.equals("en") ? english(source, reusable, keepName, review)
                        : localized(source, locale, pivot == null ? source.korean() : pivot, reusable, keepName, review);
                if (fill && !present(result.roadAddress()) && !present(result.jibunAddress())) {
                    review.record(locale, "ADDR", Issue.EMPTY);
                    continue;
                }
            } catch (InvalidText rejected) {
                rejectedText = true;
                continue;
            } catch (LimitReached exhausted) {
                // A known quality failure must never be retried merely because a sibling hit a limit.
                if (rejectedText) return Outcome.REVIEW;
                return retry ? Outcome.RETRY : Outcome.LIMIT;
            } catch (IllegalStateException providerFailure) {
                retry = true;
                continue;
            }
            if (REJECTED_ADDRESS.equals(result.addressSource())) {
                // Never replace any earlier translation or seed a reuse reference with a partial result.
                if (previous.isEmpty() && (pivot == null || officialPivot(pivot)))
                    queue.save(source, result, previous, pivot);
                rejectedText = true;
                continue;
            }
            boolean fresh = !keepName && !keepAddress(source.job(), reusable);
            queue.save(source, result, previous, pivot, fresh);
            if (!present(result.roadAddress()) && !present(result.jibunAddress()))
                review.record(locale, "ADDR", Issue.EMPTY);
        }
        if (rejectedText) return Outcome.REVIEW;
        if (retry) return Outcome.RETRY;
        if (waiting) return Outcome.WAITING;
        if (review.first != null) return Outcome.REVIEW;
        return Outcome.DONE;
    }

    static Optional<TranslationInput> hongKong(Source source, Text tw, Text old) {
        return hongKong(source, tw, old, new Review());
    }

    private static Optional<TranslationInput> hongKong(Source source, Text tw, Text old, Review review) {
        Text ko = source.korean();
        if (tw == null || !tw.current() || tw.manualOverride() || !"zh-tw".equals(tw.locale())
                || ko.toiletId() != tw.toiletId() || !ko.sourceHash().equals(tw.sourceHash())
                || !"MACHINE_TRANSLATED".equals(tw.status()) || !"TRANSLATED".equals(tw.addressStatus())
                || !"GOOGLE_NMT_KO".equals(tw.source()) || !"GOOGLE_NMT_KO".equals(tw.addressSource())
                || !present(tw.name()) || !hasAddress(tw)) {
            review.record(tw != null && tw.manualOverride() ? "MANUAL_CONFLICT" : "HK_OUTPUT_LOCAL");
            return Optional.empty();
        }

        boolean keepName = keepName(source.job(), old);
        boolean keepAddress = keepAddress(source.job(), old);
        String name = keepName ? old.name() : hongKongName(tw.name());
        String road = keepAddress ? old.roadAddress() : hongKongSpelling(tw.roadAddress());
        String jibun = keepAddress ? old.jibunAddress() : hongKongSpelling(tw.jibunAddress());
        Issue nameIssue = issue(ko.name(), name, 255);
        if (nameIssue == null && !HAN.matcher(name).find()) nameIssue = Issue.SCRIPT;
        if (nameIssue == null && ko.name().contains("화장실") && !name.contains("洗手間") && !name.contains("廁"))
            nameIssue = Issue.LOCAL;
        if (nameIssue != null) {
            review.record("zh-hk", "NAME", nameIssue);
            return Optional.empty();
        }
        Issue addressIssue = chineseAddressIssue(ko.roadAddress(), road);
        if (addressIssue == null) addressIssue = chineseAddressIssue(ko.jibunAddress(), jibun);
        if (addressIssue != null) {
            review.record("zh-hk", "ADDR", addressIssue);
            return Optional.empty();
        }
        return Optional.of(new TranslationInput(ko.toiletId(), "zh-hk", name, road, jibun, ko.sourceHash(),
                keepName ? old.source() : HONG_KONG_SOURCE, keepAddress ? old.addressSource() : HONG_KONG_SOURCE));
    }

    private static Issue chineseAddressIssue(String original, String translated) {
        if (!present(original)) return present(translated) ? Issue.LOCAL : null;
        Issue invalid = issue(original, translated, 500);
        if (invalid != null) return invalid;
        return HAN.matcher(translated).find() ? null : Issue.SCRIPT;
    }

    // Match the web's zh-HK facility vocabulary. Apply longer phrases first and leave street names intact.
    private static String hongKongName(String name) {
        return hongKongSpelling(name.replace("公共廁所", "公眾洗手間")
                .replace("公共衛生間", "公眾洗手間").replace("公共洗手間", "公眾洗手間")
                .replace("公廁", "公眾洗手間").replace("廁所", "洗手間").replace("衛生間", "洗手間")
                .replace("無障礙洗手間", "暢通易達洗手間").replace("行動洗手間", "流動洗手間")
                .replace("捷運站", "地鐵站").replace("公車站", "巴士站").replace("電梯", "升降機"));
    }

    private static String hongKongSpelling(String value) {
        if (value == null) return null;
        return value.replace('臺', '台').replace('檯', '枱').replace('衛', '衞').replace('溫', '温')
                .replace('戶', '户').replace('裡', '裏').replace('啟', '啓').replace('悅', '悦');
    }

    private TranslationInput english(Source source, Text old, boolean keepName, Review review) {
        Text ko = source.korean();
        boolean keepAddress = keepAddress(source.job(), old);
        String road = keepAddress ? old.roadAddress() : null;
        String jibun = keepAddress ? old.jibunAddress() : null;
        if (!keepAddress) {
            AddressLookup result;
            if (!present(ko.roadAddress()) || FacilityTranslationProvider.sameParcel(
                    ko.roadAddress(), ko.jibunAddress())) {
                result = officialAddress(source, ko.jibunAddress(), false);
                jibun = result.value();
            } else if (FacilityTranslationProvider.hasLocationDetail(ko.roadAddress())) {
                result = AddressLookup.failure(AddressIssue.DETAIL);
            } else {
                result = officialAddress(source, ko.roadAddress(), true);
                road = result.value();
                if (road == null && result.issue() != AddressIssue.DETAIL && present(ko.jibunAddress())
                        && !FacilityTranslationProvider.undergroundRoad(ko.roadAddress())) {
                    AddressLookup parcel = officialAddress(source, ko.jibunAddress(), false);
                    jibun = parcel.value();
                    if (jibun == null && result.issue() == AddressIssue.EMPTY) result = parcel;
                }
            }
            if (road == null && jibun == null) review.record("EN_ADDR_" + result.issue().name());
        }
        String name = keepName ? old.name() : translate(source, "ko", "en", List.of(ko.name()), true, review).values().getFirst();
        return new TranslationInput(ko.toiletId(), "en", name, road, jibun, ko.sourceHash(),
                keepName ? old.source() : "GOOGLE_NMT_KO", keepAddress ? old.addressSource()
                : road != null || jibun != null ? "MOIS_JUSO_ORIGINAL" : "MOIS_JUSO_NO_RESULT");
    }

    private static boolean keepName(Job job, Text old) {
        return job.nameUnchanged() && old != null && present(old.name());
    }

    private static boolean keepAddress(Job job, Text old) {
        return job.addressUnchanged() && old != null && hasAddress(old)
                && "TRANSLATED".equals(old.addressStatus());
    }

    private AddressLookup officialAddress(Source source, String address, boolean road) {
        if (!present(address)) return AddressLookup.failure(AddressIssue.UNKNOWN);
        queue.reserve(source);
        var result = provider.lookupAddress(address, road);
        if (result.value() == null) return result;
        Issue invalid = issue(address, result.value(), 500);
        if (invalid == null) return result;
        return AddressLookup.failure(invalid == Issue.NUMBERS ? AddressIssue.NUMBER : AddressIssue.UNKNOWN);
    }

    private TranslationInput localized(Source source, String locale, Text base, Text old, boolean keepName, Review review) {
        boolean keepAddress = keepAddress(source.job(), old) && hasAddress(base);
        List<String> fields = new ArrayList<>();
        if (!keepName) fields.add(base.name());
        if (!keepAddress && present(base.roadAddress())) fields.add(base.roadAddress());
        if (!keepAddress && present(base.jibunAddress())) fields.add(base.jibunAddress());
        var batch = translate(source, base.locale(), locale, fields, !keepName, review);
        var values = batch.values().iterator();
        String name = keepName ? old.name() : values.next();
        String method = switch (locale) {
            case "zh-tw" -> "GOOGLE_NMT_KO";
            default -> "GOOGLE_NMT_EN_PIVOT";
        };
        if (batch.addressRejected()) {
            if (!(locale.equals("ja") ? JAPANESE : HAN).matcher(name).find()) {
                review.record(locale, "NAME", Issue.SCRIPT);
                throw new InvalidText();
            }
            return new TranslationInput(base.toiletId(), locale, name, null, null,
                    source.korean().sourceHash(), method, REJECTED_ADDRESS);
        }
        String road = keepAddress ? old.roadAddress() : present(base.roadAddress()) ? values.next() : null;
        String jibun = keepAddress ? old.jibunAddress() : present(base.jibunAddress()) ? values.next() : null;
        return new TranslationInput(base.toiletId(), locale, name, road, jibun, source.korean().sourceHash(),
                keepName ? old.source() : method, keepAddress ? old.addressSource()
                : hasAddress(base) ? method : "UNAVAILABLE");
    }

    private record Batch(List<String> values, boolean addressRejected) {}

    private Batch translate(Source source, String from, String target, List<String> fields, boolean hasName, Review review) {
        if (fields.isEmpty()) return new Batch(List.of(), false);
        queue.reserve(source, () -> budget.reserve(fields));
        List<String> translated;
        try {
            translated = provider.translate(from, target, fields);
        } catch (FacilityTranslationProvider.InvalidOutput invalid) {
            String field = invalid.index < 0 ? "OUTPUT" : hasName && invalid.index == 0 ? "NAME" : "ADDR";
            review.record(target, field, invalid.issue);
            throw new InvalidText();
        }
        if (translated.size() != fields.size()) {
            review.record(target, "OUTPUT", Issue.FIELD_COUNT);
            throw new InvalidText();
        }
        boolean addressRejected = false;
        for (int i = 0; i < fields.size(); i++) {
            boolean name = hasName && i == 0;
            Issue issue = issue(fields.get(i), translated.get(i), name ? 255 : 500);
            if (issue == null) continue;
            review.record(target, name ? "NAME" : "ADDR", issue);
            // Only a number mismatch confined to addresses can leave a validated name.
            // Never retain either address, even when just one of the two failed.
            if (name || !hasName || issue != Issue.NUMBERS) throw new InvalidText();
            addressRejected = true;
        }
        return addressRejected ? new Batch(List.of(translated.getFirst()), true) : new Batch(translated, false);
    }

    private static boolean present(String value) { return value != null && !value.isBlank(); }
    private static boolean hasAddress(Text t) { return present(t.roadAddress()) || present(t.jibunAddress()); }
    private static class InvalidText extends RuntimeException {}

    enum Issue { EMPTY, LENGTH, UNSAFE, NUMBERS, FIELD_COUNT, SCRIPT, LOCAL, UNKNOWN }

    static boolean acceptable(String source, String value, int limit) {
        return issue(source, value, limit) == null;
    }

    static Issue issue(String source, String value, int limit) {
        if (!present(source) || !present(value)) return Issue.EMPTY;
        if (value.length() > limit) return Issue.LENGTH;
        if (INVALID.matcher(value).find()) return Issue.UNSAFE;
        return numbers(source).equals(numbers(value)) ? null : Issue.NUMBERS;
    }

    private static List<String> numbers(String text) {
        // Street and building order may change, but a lot such as 12-34 must stay together in order.
        return NUMBER.matcher(Normalizer.normalize(text, Normalizer.Form.NFKC)).results()
                .map(MatchResult::group).sorted().toList();
    }
}
