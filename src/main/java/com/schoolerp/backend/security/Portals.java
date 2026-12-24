package com.schoolerp.backend.security;

import com.schoolerp.backend.error.ApiException;

import java.util.List;
import java.util.Map;

/** The portals and the positions in each. */
public final class Portals {
    public static final String PLATFORM = "platform";
    public static final Map<String, List<String>> POSITIONS = Map.ofEntries(
        Map.entry("principal", List.of("management", "principal", "viceprincipal", "academics", "campushead")),
        Map.entry("administration", List.of("administrator", "office", "it")),
        Map.entry("admissions", List.of("admissionhead", "admissions", "frontoffice", "reception")),
        Map.entry("academics", List.of("coordinator", "hod", "timetable", "academichead", "activities")),
        Map.entry("examination", List.of("controller", "coordinator", "academics")),
        Map.entry("teacher", List.of("classteacher", "subjectteacher", "hod", "pe", "assistant")),
        Map.entry("student", List.of("student")),
        Map.entry("parent", List.of("parent", "guardian")),
        Map.entry("finance", List.of("accountant", "clerk", "admin", "auditor")),
        Map.entry("hr", List.of("manager", "staff", "payroll")),
        Map.entry("employee", List.of("teaching", "nonteaching")),
        Map.entry("library", List.of("librarian", "assistant")),
        Map.entry("transport", List.of("manager", "staff", "driver", "attendant")),
        Map.entry("gate", List.of("supervisor", "guard")),
        Map.entry("facilities", List.of("store", "manager", "maintenance", "procurement", "lab")),
        Map.entry("hostel", List.of("warden", "assistant")));

    private Portals() { }

    public static void check(String portal, String position) {
        if (!POSITIONS.getOrDefault(portal, List.of()).contains(position)) throw ApiException.bad("Choose a role from the list");
    }
}
