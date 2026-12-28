# Termux package relocation

The streaming archive reader, byte replacement and accompanying tests in
`deb.go`, `rewrite.go` and `relocate_test.go` are adapted from
[AntiGem, agy_ide_bridge/pkg/relocate](https://github.com/antigem/antigem/tree/1de089c28782b9ef540c21890d8149dd1f26fc0a/agy_ide_bridge/pkg/relocate)
under the [GNU GPL v3](https://www.gnu.org/licenses/gpl-3.0.html).

WizkTerm prepares its bootstrap on the build host. Its Android helper operates
on temporary package copies, keeps the APT cache intact and refuses packages
built for the former, longer WizkTerm prefix. It has no dependency on the
AntiGem server.
