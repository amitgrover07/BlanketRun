"""Map a domain event to the live channels it should fan out to (arch §3 Notification svc)."""

# Volunteer-targeted events go to that volunteer's channel; the rest refresh the org board.
VOLUNTEER_EVENTS = {"RedirectSuggested", "RunLeaseExpiring"}
ORG_BOARD_EVENTS = {"NeedChanged", "NeedPosted", "NeedCancelled", "RunClaimed", "RunExpired", "RunDelivered"}


def route(detail_type: str, data: dict):
    if detail_type in VOLUNTEER_EVENTS and data.get("volunteerId"):
        return [{"channel": f"/live/volunteer/{data['volunteerId']}",
                 "payload": {"type": detail_type, **data}}]
    if detail_type in ORG_BOARD_EVENTS and data.get("orgId"):
        return [{"channel": f"/live/org/{data['orgId']}",
                 "payload": {"type": detail_type, **data}}]
    return []
