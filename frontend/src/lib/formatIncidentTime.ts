/**
 * Formats an incident's server timestamp for display.
 * Falls back to the legacy `time` string when `reportedAt` is missing.
 */
export function formatIncidentTime(reportedAt?: string | null, fallbackTime?: string): string {
  if (reportedAt) {
    const date = new Date(reportedAt)
    if (!Number.isNaN(date.getTime())) {
      return date.toLocaleTimeString('en-NG', {
        hour: '2-digit',
        minute: '2-digit',
        hour12: true,
      })
    }
  }
  return fallbackTime || ''
}

export function formatIncidentDateTime(reportedAt?: string | null, fallbackTime?: string): string {
  if (reportedAt) {
    const date = new Date(reportedAt)
    if (!Number.isNaN(date.getTime())) {
      const now = new Date()
      const sameDay = date.toDateString() === now.toDateString()
      const yesterday = new Date(now)
      yesterday.setDate(now.getDate() - 1)
      const isYesterday = date.toDateString() === yesterday.toDateString()

      const time = date.toLocaleTimeString('en-NG', {
        hour: '2-digit',
        minute: '2-digit',
        hour12: true,
      })
      if (sameDay) return `Today, ${time}`
      if (isYesterday) return `Yesterday, ${time}`
      const day = date.toLocaleDateString('en-NG', {
        day: '2-digit',
        month: 'short',
        year: 'numeric',
      })
      return `${day}, ${time}`
    }
  }
  // Legacy rows may only have a time-of-day string with no date; don't guess "Today".
  return fallbackTime || 'Time unavailable'
}

export function formatIncidentLoggedAt(reportedAt?: string | null, fallbackTime?: string): string {
  if (reportedAt) {
    const date = new Date(reportedAt)
    if (!Number.isNaN(date.getTime())) {
      return (
        date.toLocaleString('en-NG', {
          day: '2-digit',
          month: 'short',
          year: 'numeric',
          hour: '2-digit',
          minute: '2-digit',
          hour12: true,
        }) + ' - Logged in system'
      )
    }
  }
  if (fallbackTime) return `${fallbackTime} - Logged in system`
  return 'Logged in system'
}
