# La terminal de una máquina simulada: sin el .bashrc del portátil, con el nombre de la máquina en el prompt.
export PATH=/usr/local/bin:$PATH
PS1="\[\e[1;33m\][${MAQUINA^^} ${MI_IP}]\[\e[0m\] \w\$ "
cd "${REPO:-$HOME}" 2>/dev/null
echo "Máquina ${MAQUINA^^} (IP ${MI_IP}, núcleos ${CPUSET}). Repositorio: $PWD"
[[ -f $HOME/lab-local.env ]] && source "$HOME/lab-local.env"
