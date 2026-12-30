package com.example.toiletapi.toilet.translation.refresh;

import static com.example.toiletapi.toilet.translation.refresh.FacilityNameGuard.verified;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import org.junit.jupiter.api.Test;

class FacilityNameGuardTest {
    @Test void aFloorMustRemainOnTheSameSideOfGroundLevel() {
        for (String name : List.of("Parking B3", "Parking Basement Level 3", "Parking Basement 3",
                "Parking 3rd Basement Floor"))
            assertEquals(name, verified("ko", "en", "주차장 지하 3층", name));
        assertNull(verified("ko", "en", "주차장 지하3층", "Parking 3rd Floor"));
        assertNull(verified("ko", "en", "주차장 3층", "Parking B3"));
        assertNull(verified("ko", "en", "센터 3층", "Center No. 3"));
        assertNull(verified("ko", "en", "주차장 지하1.5층", "Parking B1.5"));
        assertNull(verified("en", "ja", "Parking B3", "駐車場3階"));
        assertNull(verified("en", "zh-cn", "Parking Basement Level 3", "地下停车场3楼"));
        assertNull(verified("ko", "zh-tw", "송산2동 센터 3층", "松山3洞中心2樓"));
    }

    @Test void onlyAnExactContextualNumberCanBeNormalized() {
        assertEquals("駐車場地下3階", verified("en", "ja", "Parking B3", "駐車場地下三階"));
        assertEquals("地下2层", verified("en", "zh-cn", "Basement Level 2", "地下二层"));
        assertEquals("中心2樓", verified("ko", "zh-tw", "센터(2층)", "中心二樓"));
        assertEquals("中心2階", verified("en", "ja", "2nd floor of Center", "中心二階"));
        assertEquals("第2洗手間", verified("ko", "zh-tw", "제2화장실", "第二洗手間"));
        assertEquals("第二十", verified("ko", "zh-tw", "제2", "第二十"));
        assertEquals("第二", verified("ko", "zh-tw", "예시2", "第二"));
        assertNull(verified("ko", "zh-tw", "센터 2층", "中心三樓"));
        assertNull(verified("ko", "zh-tw", "센터 2층", "中心十二樓"));
        assertNull(verified("en", "ja", "2nd floor", "二階または三階"));
    }

    @Test void annexAndBrandMustNotDisappearOrChange() {
        assertEquals("Office Annex", verified("ko", "en", "사무소 별관", "Office Annex"));
        assertEquals("事務所別館", verified("en", "ja", "Office Annex", "事務所別館"));
        assertNull(verified("ko", "zh-tw", "사무소 별관", "辦公室"));
        assertEquals("GS Caltex", verified("ko", "zh-tw", "gs칼텍스", "GS Caltex"));
        assertNull(verified("ko", "zh-tw", "gs칼텍스", "GS"));
        assertEquals("AD能源有限公司", verified("ko", "zh-tw", "에이디에너지(주)", "AD能源有限公司"));
        assertNull(verified("ko", "zh-tw", "에이디에너지(주)", "DH能源有限公司"));
        assertNull(verified("ko", "zh-tw", "서일산업(주)장유주유소", "大因實業有限公司 江宇加油站"));
    }
}
