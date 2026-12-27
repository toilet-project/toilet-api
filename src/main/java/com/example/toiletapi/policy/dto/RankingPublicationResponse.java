package com.example.toiletapi.policy.dto;

/** enabled is the preference. Publication also requires a current explicit agreement. */
public record RankingPublicationResponse(boolean enabled, boolean agreed, String version, String contentPath) { }
