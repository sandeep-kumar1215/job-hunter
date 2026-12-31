package com.jobhunter.repo;

/**
 * What service.JobKind reads of a stored job (JobKindRepository.withoutKindAfter): its text, its place, whether it is
 * abroad, and the years MatchService found in it.
 */
public record JobText(Long id, String title, String description, String location, Boolean overseas, Integer expMin,
                      Integer expMax) {}
