"""A kamera keresése több élő hálózat mellett."""

from __future__ import annotations

import ipaddress
import socket
from collections.abc import Iterable

from .errors import CameraError
from .profile import Profile


def local_addresses() -> list[str]:
    """A gép saját IPv4-címei, külső forgalom nélkül."""
    found: list[str] = []
    try:
        found += socket.gethostbyname_ex(socket.gethostname())[2]
    except OSError:
        pass
    # A UDP connect nem küld csomagot, csak kiválasztja a helyi címet.
    for probe in ("192.0.2.1", "192.168.10.1", "192.168.100.1"):
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            try:
                s.connect((probe, 9))
                found.append(s.getsockname()[0])
            except OSError:
                pass
    unique = dict.fromkeys(found)
    return [a for a in unique if not a.startswith(("127.", "0.", "169.254."))]


def matching_local_address(host: str, addresses: Iterable[str]) -> str:
    """Az a helyi cím, amelyik a kamerával egy /24-es hálózatban van."""
    try:
        network = ipaddress.ip_network(f"{host}/24", strict=False)
    except ValueError:
        return ""
    matches = [a for a in addresses if ipaddress.ip_address(a) in network]
    return matches[0] if len(matches) == 1 else ""


def candidates(profile: Profile, others: Iterable[Profile], addresses: Iterable[str]) -> list[Profile]:
    """Kipróbálandó beállítások: a megadott, a kapott IP-ből sejtett, a többi profil címe."""
    addresses = list(addresses)
    hosts = [profile.host]
    hosts += [str(ipaddress.ip_network(f"{a}/24", strict=False)[1]) for a in addresses]
    hosts += [other.host for other in others]
    result = []
    for host in dict.fromkeys(hosts):
        if host in addresses:
            continue
        bind = profile.bind_address or matching_local_address(host, addresses)
        result.append(profile.with_overrides(host=host, bind_address=bind))
    return result


def discover(profiles: Iterable[Profile], identify) -> Profile:
    """Az első beállítás, amelyre az `identify` kameraként ismer rá."""
    items = list(profiles)
    for item in items:
        quick = item.with_overrides(retries=0, timeout=min(item.timeout, 2.0))
        try:
            identify(quick)
            return item
        except CameraError:
            continue
    raise CameraError("not_discovered", hosts=", ".join(p.host for p in items))
