package com.knowledgebase.search.infrastructure;

import com.knowledgebase.processing.infrastructure.JobRepository;
import org.springframework.stereotype.Component;

import java.lang.management.ManagementFactory;
import java.lang.management.OperatingSystemMXBean;

/**
 * Decides whether search should run its six ranking tiers concurrently (fast path) or
 * sequentially on the calling thread (Section 7.3) — quality never changes, only whether
 * tier execution competes for cores with an actively-processing job.
 */
@Component
public class ResourceMonitor {

    private final JobRepository jobRepository;
    private final OperatingSystemMXBean osBean = ManagementFactory.getOperatingSystemMXBean();

    public ResourceMonitor(JobRepository jobRepository) {
        this.jobRepository = jobRepository;
    }

    public boolean isConstrained() {
        boolean jobActive = jobRepository.countByStatus("processing") > 0;
        double load = osBean.getSystemLoadAverage();
        int cores = Runtime.getRuntime().availableProcessors();
        return jobActive || (load > 0 && load > cores * 0.75);
    }
}
