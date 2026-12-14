# Request HOLD / Release API

Base path: `/request-handling`

These endpoints use the existing portal JWT authentication and branch scope. Only users whose signed token has `sysRole=Checker`, or portal administrators, can put requests on HOLD or release them. The existing maker-checker rule is enforced for non-admin checkers.

## Put a pending request on HOLD

`PATCH /request-handling/{module}/{id}/hold`

```json
{
  "reason": "Supporting documents are incomplete. Please verify the address proof."
}
```

Only `PENDING` requests can be held. A non-admin checker cannot hold a request they created or last edited.

## Release a held request

`PATCH /request-handling/{module}/{id}/release`

```json
{
  "remarks": "Required documents verified; return to checker queue."
}
```

The request returns to `PENDING`; it is not automatically approved. The checker must use the existing `/decision` endpoint after review.

## View HOLD history

`GET /request-handling/{module}/{id}/hold-history`

Returns the HOLD / RELEASE actions, reason, actor, role and timestamp. The caller must have access to the request's branch.

## Filter HOLD requests

`GET /request-handling/{module}?status=HOLD`

The `/counts` endpoint now also returns `onHold` totals globally and per configured module.

## Notes

- The `MB005002` migration must be applied before deploying the new controller.
- The controller's current `RequestModules` registry covers MB004001 through MB004010. It does not currently register MB004011 through MB004016, so those modules need their own existing portal workflow/schema mapping before these endpoints can target them safely.
- This patch does not add customer-app HOLD notifications or customer-facing hold-reason APIs.
