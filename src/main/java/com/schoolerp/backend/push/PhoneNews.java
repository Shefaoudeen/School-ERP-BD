package com.schoolerp.backend.push;

import java.util.List;

/** New notices of a school, for the phones of the people they are meant for. by: the person who caused them, who is not told, or null. */
public record PhoneNews(Long schoolId, Long by, List<Item> items) {
    /**
     * audience: names of positions, or "*all". person and classId are empty when the notice is not for one person or class.
     * locked: what a locked phone shows, or empty for a sentence chosen by the page. urgent: also in quiet hours.
     */
    public record Item(String portal, List<String> audience, String person, String classId, String page, String locked, boolean urgent) { }
}
