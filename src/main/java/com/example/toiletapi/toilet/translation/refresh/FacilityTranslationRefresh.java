package com.example.toiletapi.toilet.translation.refresh;

import static com.example.toiletapi.toilet.translation.ToiletTranslationModels.*;
import static com.example.toiletapi.toilet.translation.refresh.FacilityTranslationQueue.*;

import com.example.toiletapi.toilet.translation.TranslationCharacterBudget;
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

    Optional<Outcome> runOne(boolean external) {
        boolean allowCalls = external && provider != null;
        return queue.claim(allowCalls).map(job -> {
            Outcome result;
            try {
                result = queue.source(job).map(source -> refresh(source, allowCalls)).orElse(Outcome.DONE);
            } catch (LimitReached limit) {
                result = Outcome.LIMIT;
            } catch (RuntimeException failed) {
                // Includes a changed source or a failed save. The token fences newer events.
                result = Outcome.RETRY;
            }
            queue.finish(job, result);
            return result;
        });
    }

    private Outcome refresh(Source source, boolean allowCalls) {
        if (!present(source.korean().name())) return Outcome.REVIEW;
        boolean review = false;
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
                    review |= !row.current() || !present(row.name()) || !hasAddress(row);
                    continue;
                }
            }
            // Never reuse data from an older edit when several changes have been coalesced.
            Text reusable = previous.filter(row -> fill || row.sourceHash().equals(source.job().previousHash()))
                    .orElse(null);
            // Never dispatch zh-HK to a separately billed model or copy another facility's derived row.
            if (locale.equals("zh-hk")) {
                Text tw = queue.current(source, "zh-tw").orElse(null);
                Optional<TranslationInput> hk = hongKong(source, tw, reusable);
                if (hk.isPresent()) queue.save(source, hk.get(), previous, tw);
                else review = true;
                continue;
            }
            Text pivot = null;
            if (locale.equals("ja") || locale.equals("zh-cn")) {
                pivot = queue.current(source, "en")
                        .filter(en -> en.current() && present(en.name())
                                && en.sourceHash().equals(source.korean().sourceHash())).orElse(null);
                if (pivot == null) {
                    if (allowCalls) review = true;
                    else waiting = true;
                    continue;
                }
            }
            if (fill && pivot != null && !officialPivot(pivot)) {
                review = true;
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
                result = locale.equals("en") ? english(source, reusable, keepName)
                        : localized(source, locale, pivot == null ? source.korean() : pivot, reusable, keepName);
                if (fill && !present(result.roadAddress()) && !present(result.jibunAddress())) {
                    review = true;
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
            review |= !present(result.roadAddress()) && !present(result.jibunAddress());
        }
        if (rejectedText) return Outcome.REVIEW;
        if (retry) return Outcome.RETRY;
        if (waiting) return Outcome.WAITING;
        if (review) return Outcome.REVIEW;
        return Outcome.DONE;
    }

    static Optional<TranslationInput> hongKong(Source source, Text tw, Text old) {
        Text ko = source.korean();
        if (tw == null || !tw.current() || tw.manualOverride() || !"zh-tw".equals(tw.locale())
                || ko.toiletId() != tw.toiletId() || !ko.sourceHash().equals(tw.sourceHash())
                || !"MACHINE_TRANSLATED".equals(tw.status()) || !"TRANSLATED".equals(tw.addressStatus())
                || !"GOOGLE_NMT_KO".equals(tw.source()) || !"GOOGLE_NMT_KO".equals(tw.addressSource())
                || !present(tw.name()) || !hasAddress(tw)) return Optional.empty();

        boolean keepName = keepName(source.job(), old);
        boolean keepAddress = keepAddress(source.job(), old);
        String name = keepName ? old.name() : hongKongName(tw.name());
        String road = keepAddress ? old.roadAddress() : hongKongSpelling(tw.roadAddress());
        String jibun = keepAddress ? old.jibunAddress() : hongKongSpelling(tw.jibunAddress());
        if (!acceptable(ko.name(), name, 255) || !HAN.matcher(name).find()
                || (ko.name().contains("화장실") && !name.contains("洗手間") && !name.contains("廁"))) {
            diagnostic("zh-hk", "name", HAN.matcher(name).find() ? Issue.LOCAL_NAME : Issue.MISSING_SCRIPT);
            return Optional.empty();
        }
        if (!validChineseAddress(ko.roadAddress(), road) || !validChineseAddress(ko.jibunAddress(), jibun)) {
            diagnostic("zh-hk", "address", Issue.LOCAL_ADDRESS);
            return Optional.empty();
        }
        return Optional.of(new TranslationInput(ko.toiletId(), "zh-hk", name, road, jibun, ko.sourceHash(),
                keepName ? old.source() : HONG_KONG_SOURCE, keepAddress ? old.addressSource() : HONG_KONG_SOURCE));
    }

    private static boolean validChineseAddress(String original, String translated) {
        return present(original) ? acceptable(original, translated, 500) && HAN.matcher(translated).find()
                : !present(translated);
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

    private TranslationInput english(Source source, Text old, boolean keepName) {
        Text ko = source.korean();
        boolean keepAddress = keepAddress(source.job(), old);
        String road = keepAddress ? old.roadAddress() : officialAddress(source, ko.roadAddress(), true);
        String jibun = keepAddress ? old.jibunAddress()
                : road == null ? officialAddress(source, ko.jibunAddress(), false) : null;
        String name = keepName ? old.name() : translate(source, "ko", "en", List.of(ko.name()), true).values().getFirst();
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

    private String officialAddress(Source source, String address, boolean road) {
        if (!present(address)) return null;
        queue.reserve(source);
        return provider.englishAddress(address, road)
                .filter(value -> acceptable(address, value, 500)).orElse(null);
    }

    private TranslationInput localized(Source source, String locale, Text base, Text old, boolean keepName) {
        boolean keepAddress = keepAddress(source.job(), old) && hasAddress(base);
        List<String> fields = new ArrayList<>();
        if (!keepName) fields.add(base.name());
        if (!keepAddress && present(base.roadAddress())) fields.add(base.roadAddress());
        if (!keepAddress && present(base.jibunAddress())) fields.add(base.jibunAddress());
        var batch = translate(source, base.locale(), locale, fields, !keepName);
        var values = batch.values().iterator();
        String name = keepName ? old.name() : values.next();
        String method = switch (locale) {
            case "zh-tw" -> "GOOGLE_NMT_KO";
            default -> "GOOGLE_NMT_EN_PIVOT";
        };
        if (batch.addressRejected()) {
            if (!(locale.equals("ja") ? JAPANESE : HAN).matcher(name).find()) {
                diagnostic(locale, "name", Issue.MISSING_SCRIPT);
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

    private Batch translate(Source source, String from, String target, List<String> fields, boolean hasName) {
        if (fields.isEmpty()) return new Batch(List.of(), false);
        queue.reserve(source, () -> budget.reserve(fields));
        var translated = provider.translate(from, target, fields);
        if (translated.size() != fields.size()) {
            diagnostic(target, "response", Issue.FIELD_COUNT);
            throw new InvalidText();
        }
        boolean addressRejected = false;
        for (int i = 0; i < fields.size(); i++) {
            boolean name = hasName && i == 0;
            Issue issue = issue(fields.get(i), translated.get(i), name ? 255 : 500);
            if (issue == null) continue;
            diagnostic(target, name ? "name" : "address", issue);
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

    private enum Issue { EMPTY, LENGTH, UNSAFE, NUMBERS, FIELD_COUNT, MISSING_SCRIPT, LOCAL_NAME, LOCAL_ADDRESS }

    private static void diagnostic(String locale, String field, Issue issue) {
        log.info("Facility translation review: locale={} field={} reason={}", locale, field, issue);
    }

    static boolean acceptable(String source, String value, int limit) {
        return issue(source, value, limit) == null;
    }

    private static Issue issue(String source, String value, int limit) {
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
