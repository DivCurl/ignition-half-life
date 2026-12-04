def onTagChange(initialChange, newValue, previousValue, event, executionCount):
	# A kill in a match on the gateway: an ordinary Ignition script reacting to the game
	if initialChange or newValue.value is None:
		return
	last = system.tag.readBlocking(["[GameHalfLife]Totals/LastEvent"])[0].value
	payload = {"title": "FRAG", "text": u"Kill %s: %s" % (newValue.value, last)}
	for s in system.perspective.getSessionInfo(projectFilter="HalfLifeShowcase"):
		system.perspective.sendMessage("gameToast", payload, scope="session", sessionId=s.id)
