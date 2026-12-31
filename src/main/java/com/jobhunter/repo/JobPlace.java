package com.jobhunter.repo;

/** A stored job abroad, its place and the region it is in now (JobKindRepository.abroadAfter). */
public record JobPlace(Long id, String location, String region) {}
