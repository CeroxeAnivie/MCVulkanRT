"""Frame timing limits shared by the manual and formal capture reports."""

P95_LIMIT_NS = 10_000_000
MAX_LIMIT_NS = 16_670_000


def interpolated_percentile(sorted_intervals, percent):
    index, remainder = divmod((len(sorted_intervals) - 1) * percent, 100)
    lower = sorted_intervals[index]
    upper = sorted_intervals[min(index + 1, len(sorted_intervals) - 1)]
    return lower + (upper - lower) * remainder / 100
