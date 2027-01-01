"""Fake internet services, for the tests of the code that calls them (server/fetching.py): a request is answered from a list, and nothing leaves
this computer. Everything else is the real way out, so which address may be asked, where an answer may lead and how much of it is read are
looked at as always."""

import email.message
import io
import urllib.request
import urllib.response
from unittest import mock


def reply(status: int = 200, body: bytes = b"", **headers):
    """What a service says. Content_Type="image/png" is its Content-Type."""
    return status, body, {name.replace("_", "-"): value for name, value in headers.items()}


def leads_to(where: str):
    return reply(302, Location=where)


class Services:
    """`with Services(reply(200, b"{}"), OSError("cut")) as s:` the first request gets the first of them, and so on: an error is what the line does.
    `s.asked`: the addresses that were asked, `s.tokens`: the Authorization that each of them got."""

    def __init__(self, *answers):
        self.answers = list(answers)
        self.asked: list[str] = []
        self.tokens: list[str | None] = []

    def _open(self, req):
        self.asked.append(req.full_url)
        self.tokens.append(req.get_header("Authorization"))
        if not self.answers:
            raise AssertionError(f"one request too many: {req.full_url}")
        said = self.answers.pop(0)
        if isinstance(said, BaseException):
            raise said
        status, body, headers = said
        named = email.message.Message()
        for name, value in headers.items():
            named[name] = value
        r = urllib.response.addinfourl(io.BytesIO(body), named, req.full_url, status)
        r.msg = ""
        return r

    def __enter__(self):
        self._stand_ins = [
            mock.patch.object(urllib.request.HTTPSHandler, "https_open", lambda _, req: self._open(req)),
            mock.patch.object(urllib.request.HTTPHandler, "http_open", lambda _, req: self._open(req)),  # nobody should: then it is in `asked`
        ]
        for p in self._stand_ins:
            p.start()
        return self

    def __exit__(self, *_):
        for p in reversed(self._stand_ins):
            p.stop()
